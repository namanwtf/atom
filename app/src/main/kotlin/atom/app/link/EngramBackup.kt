package atom.app.link

import android.content.Context
import android.util.Log
import atom.app.agent.LearnedSteps
import atom.extend.Extend
import atom.extend.RestoreDone
import atom.extend.RestoreOffer
import atom.extend.skills.SkillCopies
import atom.extend.skills.SkillCopy
import atom.extend.skills.SkillInfo
import atom.extend.skills.SkillOrigin
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import java.security.MessageDigest
import java.util.Base64

/**
 * Skills and learned routines stay in ATOM, which runs them and where the person manages them. Engram keeps a copy
 * (memory.skill.put) so a fresh ATOM on another phone can get them back (memory.skills), and hears when one is used
 * (memory.skill.used). Copies go out in the background when something changed, a few seconds after the last change;
 * only what differs from the last copy Engram took is sent. An Engram that does not offer these calls yet is asked
 * again hours later, and ATOM works exactly as before.
 *
 * The planning and the checks are pure ([entries], [plan], [restorable], [routine]), so they are unit-tested.
 */
internal object EngramBackup {
    private const val TAG = "AtomEngram"
    private const val PREFS = "atom4_engram_backup"
    private const val KEY_SENT = "sent"
    private const val KEY_RESTORE_DISMISSED = "restore_dismissed"
    private const val DEBOUNCE_MS = 5_000L
    private const val START_DELAY_MS = 30_000L
    private const val NOT_OFFERED_WAIT_MS = 6 * 3_600_000L

    /** A copy goes in one Link message: requests stay under this many bytes once encoded. */
    const val MAX_REQUEST_BYTES = 240_000
    const val MAX_ROUTINE_STEPS = 20
    const val MAX_STEP_CHARS = 200

    private val json = Json { ignoreUnknownKeys = true }

    /** One skill or routine as Engram keeps it. Built-in skills go by name and version only. */
    data class Entry(
        val id: String,
        val name: String,
        val description: String,
        val origin: String,
        val enabled: Boolean,
        val body: String,
        val files: Map<String, ByteArray> = emptyMap(),
        val updatedAt: Long,
        val version: String? = null,
        val deleted: Boolean = false,
        /** Files not copied for their size, named so Engram can say the copy is partial. */
        val left: List<String> = emptyList(),
    )

    fun skillId(info: SkillInfo): String = (if (info.origin == SkillOrigin.BuiltIn) "builtin:" else "skill:") + info.name

    fun routineId(r: LearnedSteps.Routine): String =
        "learned:" + sha256(r.words.joinToString(" ") + "|" + r.apps.joinToString(",") + "|" + r.savedAt).take(16)

    fun routineEntry(r: LearnedSteps.Routine): Entry = Entry(
        id = routineId(r),
        name = LearnedSteps.title(r).take(120),
        description = "Steps that worked in " + r.apps.joinToString(", "),
        origin = "learned",
        enabled = true,
        body = json.encodeToString(LearnedSteps.Routine.serializer(), r),
        updatedAt = r.savedAt,
    )

    /** The entry for a skill: a built-in one by name and [version]; an installed one with its files, fitted to one message. */
    fun skillEntry(info: SkillInfo, packed: SkillCopies.Packed?, version: String, now: Long): Entry? = when (info.origin) {
        SkillOrigin.BuiltIn -> Entry(skillId(info), info.name, info.manifest.description, "builtin", info.enabled, "", updatedAt = now, version = version)
        SkillOrigin.User -> packed?.let {
            fit(Entry(skillId(info), info.name, info.manifest.description, "user", info.enabled, it.copy.skillMd, it.copy.files, now, left = it.left))
        }
    }

    /** [e] with its largest files left out until the request fits [MAX_REQUEST_BYTES]. */
    fun fit(e: Entry): Entry {
        var cur = e
        while (cur.files.isNotEmpty() && encoded(cur).length > MAX_REQUEST_BYTES) {
            val biggest = cur.files.maxBy { it.value.size }.key
            cur = cur.copy(files = cur.files - biggest, left = cur.left + biggest)
        }
        return cur
    }

    fun encoded(e: Entry): String = toJson(e).toString()

    fun toJson(e: Entry): JsonObject = buildJsonObject {
        put("id", e.id)
        put("name", e.name)
        put("description", e.description.take(1_024))
        put("origin", e.origin)
        put("enabled", e.enabled)
        put("body", e.body)
        if (e.files.isNotEmpty()) {
            put("files", buildJsonArray {
                e.files.toSortedMap().forEach { (path, bytes) ->
                    add(buildJsonObject {
                        put("path", path)
                        put("base64", Base64.getEncoder().encodeToString(bytes))
                    })
                }
            })
        }
        if (e.left.isNotEmpty()) put("filesLeftOut", buildJsonArray { e.left.forEach { add(JsonPrimitive(it)) } })
        e.version?.let { put("version", it) }
        if (e.deleted) put("deleted", true)
        put("updatedAt", e.updatedAt)
    }

    /** What the entry holds, without when it was sent: unchanged content is not sent again. */
    fun hash(e: Entry): String = sha256(toJson(e.copy(updatedAt = 0)).toString())

    /** A skill or routine gone from this phone, as Engram is told: switched off, nothing left in it. */
    fun gone(id: String, now: Long): Entry {
        val origin = when {
            id.startsWith("builtin:") -> "builtin"
            id.startsWith("learned:") -> "learned"
            else -> "user"
        }
        return Entry(id, id.substringAfter(':'), "", origin, enabled = false, body = "", updatedAt = now, deleted = true)
    }

    data class Plan(val put: List<Entry>, val gone: List<String>)

    /** What to send: entries whose content differs from what Engram last took ([sent], id to hash), and ids now gone. */
    fun plan(current: List<Entry>, sent: Map<String, String>): Plan {
        val ids = current.map { it.id }.toSet()
        return Plan(current.filter { sent[it.id] != hash(it) }, sent.keys.filter { it !in ids }.sorted())
    }

    // --- Restore ---

    /** How often Engram heard a kept skill or routine was loaded, finished its task, or failed. */
    data class Uses(val loaded: Int = 0, val done: Int = 0, val failed: Int = 0)

    /**
     * A skill or routine as Engram gives it back (Engram's step-6 spec, memory.skills). A [deleted] one is a tombstone:
     * kept 30 days with nothing in it. [partial] says files were left out for their size ([filesLeftOut] names them).
     */
    data class Remote(
        val id: String,
        val name: String,
        val origin: String,
        val enabled: Boolean,
        val deleted: Boolean,
        val body: String,
        val files: Map<String, ByteArray>,
        val description: String = "",
        val version: String? = null,
        val updatedAt: Long = 0,
        val filesLeftOut: List<String> = emptyList(),
        val partial: Boolean = false,
        val keptAt: Long = 0,
        val lastUsedAt: Long? = null,
        val uses: Uses = Uses(),
    )

    /** One `memory.skills` page: whole records sorted by id, the cursor for the next page (null on the last), the total. */
    data class SkillsPage(val skills: List<Remote>, val nextCursor: String?, val total: Int?)

    fun skillsPage(result: JsonObject): SkillsPage = SkillsPage(
        skills = remotes(result),
        nextCursor = (result["nextCursor"] as? JsonPrimitive)?.takeIf { it.isString }?.content?.takeIf { it.isNotBlank() },
        total = (result["total"] as? JsonPrimitive)?.intOrNull,
    )

    /** At most this many pages are read for one restore offer. */
    const val MAX_SKILL_PAGES = 50

    /** Whether Engram kept a copy ATOM sent: `stale` means Engram already holds a newer one and kept that instead. */
    enum class PutResult { Kept, Stale, NotKept }

    fun putResult(result: JsonObject): PutResult {
        val stale = (result["stale"] as? JsonPrimitive)?.booleanOrNull == true
        val ok = (result["ok"] as? JsonPrimitive)?.booleanOrNull
        val status = (result["status"] as? JsonPrimitive)?.takeIf { it.isString }?.content
        return when {
            stale -> PutResult.Stale
            ok == false -> PutResult.NotKept
            ok == true || status == "stored" -> PutResult.Kept
            // An Engram from before the spec answers without these fields; an answer that is not an error is a keep.
            ok == null && status == null -> PutResult.Kept
            else -> PutResult.NotKept
        }
    }

    fun remotes(result: JsonObject): List<Remote> = (result["skills"] as? JsonArray).orEmpty().mapNotNull { el ->
        val o = el as? JsonObject ?: return@mapNotNull null
        val id = o.str("id")?.takeIf { it.isNotBlank() && it.length <= 200 } ?: return@mapNotNull null
        val files = (o["files"] as? JsonArray).orEmpty().mapNotNull { f ->
            val fo = f as? JsonObject ?: return@mapNotNull null
            val path = fo.str("path") ?: return@mapNotNull null
            val bytes = fo.str("base64")?.let { runCatching { Base64.getDecoder().decode(it) }.getOrNull() } ?: return@mapNotNull null
            path to bytes
        }.toMap()
        Remote(
            id = id,
            name = o.str("name").orEmpty(),
            origin = o.str("origin").orEmpty(),
            enabled = (o["enabled"] as? JsonPrimitive)?.booleanOrNull ?: true,
            deleted = (o["deleted"] as? JsonPrimitive)?.booleanOrNull ?: false,
            body = o.str("body").orEmpty(),
            files = files,
            description = o.str("description").orEmpty(),
            version = o.str("version"),
            updatedAt = (o["updatedAt"] as? JsonPrimitive)?.longOrNull ?: 0L,
            filesLeftOut = (o["filesLeftOut"] as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content },
            partial = (o["partial"] as? JsonPrimitive)?.booleanOrNull == true,
            keptAt = (o["keptAt"] as? JsonPrimitive)?.longOrNull ?: 0L,
            lastUsedAt = (o["lastUsedAt"] as? JsonPrimitive)?.longOrNull,
            uses = (o["uses"] as? JsonObject)?.let { u ->
                Uses(
                    loaded = (u["loaded"] as? JsonPrimitive)?.intOrNull ?: 0,
                    done = (u["done"] as? JsonPrimitive)?.intOrNull ?: 0,
                    failed = (u["failed"] as? JsonPrimitive)?.intOrNull ?: 0,
                )
            } ?: Uses(),
        )
    }

    /**
     * What a phone can get back: only a fresh install (no installed skills, no routines), and only installed skills and
     * routines that were not deleted and still hold something. Built-in skills come with the app.
     */
    fun restorable(remote: List<Remote>, installedUser: Set<String>, routines: Int): List<Remote> {
        if (installedUser.isNotEmpty() || routines > 0) return emptyList()
        return remote.filter { r ->
            !r.deleted && r.body.isNotBlank() && when (r.origin) {
                "user" -> r.name.isNotBlank()
                "learned" -> routine(r) != null
                else -> false
            }
        }.distinctBy { it.id }
    }

    /** The routine a remote entry holds, checked; null when it does not read as one. */
    fun routine(r: Remote): LearnedSteps.Routine? {
        val routine = runCatching { json.decodeFromString(LearnedSteps.Routine.serializer(), r.body) }.getOrNull() ?: return null
        if (routine.apps.isEmpty() || routine.steps.isEmpty() || routine.steps.size > MAX_ROUTINE_STEPS) return null
        if ((routine.steps + routine.filled).any { it.length > MAX_STEP_CHARS }) return null
        // A copy Engram kept only in part never runs again on its own (LearnedSteps.replayable).
        return routine.copy(misses = 0, partial = routine.partial || r.partial)
    }

    /**
     * The names of what came back without some files: skills restored without the files Engram left out for size,
     * and partial routines. The person is told in plain words.
     */
    fun partlyRestored(list: List<Remote>, installed: List<String>, routines: List<Remote>): List<String> =
        (list.filter { it.origin == "user" && it.partial && it.name in installed } + routines.filter { it.partial })
            .map { it.name }.distinct()

    // --- On the phone ---

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mutex = Mutex()
    @Volatile private var pending: Job? = null
    @Volatile private var unavailableUntil = 0L
    @Volatile private var offered: List<Remote>? = null

    /** Watches skills and routines from app start; the first copy goes out a little after start, nothing before. */
    fun start(context: Context) {
        val app = context.applicationContext
        LearnedSteps.onSaved = { changed(app) }
        scope.launch {
            delay(START_DELAY_MS)
            if (EngramClient.find(app) == null) return@launch
            sync(app)
            Extend.skillStore(app).skills.drop(1).collect { changed(app) }
        }
    }

    /** Something changed: copies go out [DEBOUNCE_MS] after the last change. */
    fun changed(context: Context) {
        val app = context.applicationContext
        pending?.cancel()
        pending = scope.launch {
            delay(DEBOUNCE_MS)
            sync(app)
        }
    }

    private suspend fun sync(app: Context) = mutex.withLock {
        if (System.currentTimeMillis() < unavailableUntil || EngramClient.find(app) == null) return@withLock
        val now = System.currentTimeMillis()
        val version = runCatching { app.packageManager.getPackageInfo(app.packageName, 0).versionName }.getOrNull().orEmpty()
        val store = Extend.skillStore(app)
        val skills = store.skills.value.mapNotNull { info ->
            val packed = if (info.origin == SkillOrigin.User) SkillCopies.pack(info.name, store.files(info.name), { store.read(info.name, it) }) else null
            skillEntry(info, packed, version, now)
        }
        val routines = LearnedSteps.all(app).map(::routineEntry)
        val prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val sent = readSent(prefs.getString(KEY_SENT, null)).toMutableMap()
        val plan = plan(skills + routines, sent)
        for (e in plan.put + plan.gone.map { gone(it, now) }) {
            when (val r = EngramClient.askQuietly(app) { EngramMemory.skillPut(it, toJson(e)) }) {
                is EngramMemory.Reply.Ok -> when (putResult(r.result)) {
                    // Stale: Engram holds a newer copy (from another phone) and kept that; sending ours again would not
                    // change it, so it counts as sent until this phone's copy changes again.
                    PutResult.Kept, PutResult.Stale -> if (e.deleted) sent.remove(e.id) else sent[e.id] = hash(e)
                    PutResult.NotKept -> Log.i(TAG, "skill copy not kept: ${e.id.substringBefore(':')}")
                }
                is EngramMemory.Reply.Failed -> {
                    if (EngramMemory.notOffered(r)) unavailableUntil = System.currentTimeMillis() + NOT_OFFERED_WAIT_MS
                    Log.i(TAG, "skill copy not kept: ${r.code} ${r.name}")
                    break
                }
            }
        }
        prefs.edit().putString(KEY_SENT, writeSent(sent)).apply()
    }

    /** A routine guided a run; [outcome] is how the run ended. */
    fun routineUsed(context: Context, r: LearnedSteps.Routine, outcome: String) = used(context, routineId(r), outcome)

    /** A skill was loaded for a task. */
    fun skillUsed(context: Context, name: String) {
        val app = context.applicationContext
        val info = runCatching { Extend.skillStore(app).get(name) }.getOrNull() ?: return
        used(app, skillId(info), "loaded")
    }

    private fun used(context: Context, id: String, outcome: String) {
        if (System.currentTimeMillis() < unavailableUntil) return
        val app = context.applicationContext
        if (EngramClient.find(app) == null) return
        scope.launch {
            val r = EngramClient.askQuietly(app) { EngramMemory.skillUsed(it, id, outcome) }
            if (r is EngramMemory.Reply.Failed && EngramMemory.notOffered(r)) unavailableUntil = System.currentTimeMillis() + NOT_OFFERED_WAIT_MS
        }
    }

    /** On a fresh install linked to Engram: how many skills and routines can come back. */
    suspend fun offer(context: Context): RestoreOffer? {
        val app = context.applicationContext
        val prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (prefs.getBoolean(KEY_RESTORE_DISMISSED, false) || EngramClient.find(app) == null) return null
        val installed = Extend.skillStore(app).skills.value.filter { it.origin == SkillOrigin.User }.map { it.name }.toSet()
        val routines = LearnedSteps.count(app)
        if (installed.isNotEmpty() || routines > 0) return null
        val remote = readAll(app) ?: return null
        val list = restorable(remote, installed, routines)
        offered = list
        return list.takeIf { it.isNotEmpty() }?.let { RestoreOffer(it.size) }
    }

    /**
     * Every record Engram keeps for ATOM, page by page. A cursor Engram no longer knows (-32602) starts the reading over
     * once, without one. Null when Engram does not answer.
     */
    private suspend fun readAll(app: Context): List<Remote>? = readPages { cursor ->
        when (val r = EngramClient.askQuietly(app) { EngramMemory.skills(it, cursor) }) {
            is EngramMemory.Reply.Ok -> PageRead.Page(skillsPage(r.result))
            is EngramMemory.Reply.Failed -> if (r.code == -32602 && cursor != null) PageRead.StaleCursor else PageRead.Failed
        }
    }

    sealed interface PageRead {
        data class Page(val page: SkillsPage) : PageRead
        data object StaleCursor : PageRead
        data object Failed : PageRead
    }

    /** Follows `nextCursor` across pages with [read]; a stale cursor restarts once. Pure, so it is unit-tested. */
    suspend fun readPages(maxPages: Int = MAX_SKILL_PAGES, read: suspend (String?) -> PageRead): List<Remote>? {
        val out = LinkedHashMap<String, Remote>()
        var cursor: String? = null
        var restarted = false
        var pages = 0
        while (pages < maxPages) {
            pages++
            when (val r = read(cursor)) {
                is PageRead.Page -> {
                    r.page.skills.forEach { out[it.id] = it }
                    cursor = r.page.nextCursor ?: return out.values.toList()
                }
                PageRead.StaleCursor -> {
                    if (restarted) return null
                    restarted = true
                    out.clear()
                    cursor = null
                }
                PageRead.Failed -> return null
            }
        }
        return out.values.toList()
    }

    /** Brings back what [offer] found: skills through the store's checked install, routines into the routine file. */
    suspend fun restore(context: Context): RestoreDone {
        val app = context.applicationContext
        val list = offered ?: run {
            offer(app)
            offered
        }.orEmpty()
        val copies = list.filter { it.origin == "user" }.map { SkillCopy(it.name, it.body, it.files) }
        val report = SkillCopies.install(Extend.skillStore(app), copies)
        val learned = list.filter { it.origin == "learned" && routine(it) != null }
        val routines = learned.mapNotNull(::routine)
        if (routines.isNotEmpty()) {
            synchronized(LearnedSteps.lock) {
                val file = LearnedSteps.file(app)
                LearnedSteps.save(file, routines.fold(LearnedSteps.load(file)) { acc, r -> LearnedSteps.add(acc, r) })
            }
        }
        dismiss(app)
        offered = null
        return RestoreDone(report.installed.size + routines.size, report.skipped, partlyRestored(list, report.installed, learned))
    }

    fun dismiss(context: Context) {
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY_RESTORE_DISMISSED, true).apply()
    }

    fun readSent(raw: String?): Map<String, String> = raw?.let {
        runCatching { (json.parseToJsonElement(it) as? JsonObject)?.mapValues { (_, v) -> (v as JsonPrimitive).content } }.getOrNull()
    }.orEmpty()

    fun writeSent(sent: Map<String, String>): String = buildJsonObject { sent.toSortedMap().forEach { (k, v) -> put(k, v) } }.toString()

    private fun JsonObject.str(key: String): String? = (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content

    private fun sha256(text: String): String =
        MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
}
