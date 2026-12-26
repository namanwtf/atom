package atom.app.agent

import atom.core.llm.ChatMessage
import atom.core.llm.ContentPart
import atom.core.llm.Role
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File

/**
 * Steps that worked: after a phone task that ATOM checked and found done ("Verified"), the steps it took are kept
 * (open which app, tap what, type where). When a later request is like it, those steps go to the model as a hint, so
 * it does not have to find its way again. The model still reads the screen and checks every step; the hint only
 * saves exploring.
 *
 * Kept on this phone only, in one small file. What the user typed is never kept (a typing step says only that text
 * was typed), and an element named in the request itself (a contact, a song) is kept as "the one named in the
 * request", so the steps fit the next request with other names. The building and matching are pure, so they are
 * unit-tested.
 */
internal object LearnedSteps {
    /** One tool call of a finished run and its result. */
    data class Call(val name: String, val argumentsJson: String, val result: String?, val isError: Boolean)

    @Serializable
    data class Routine(
        /** The request's words, for matching. */
        val words: List<String>,
        /** The apps the steps opened, by name. */
        val apps: List<String>,
        val steps: List<String>,
        val savedAt: Long,
        val uses: Int = 0,
        /** The request as the user typed it, shortened, so Settings can show what each routine is for. */
        val request: String = "",
        /** Runs in a row that used these steps and failed; at [MAX_MISSES] the routine is dropped. */
        val misses: Int = 0,
        /**
         * The request with what changes from one time to the next replaced by blanks ("Make a note called {1} with
         * the text {2}"): the text typed and the items tapped that the request itself named. Empty when nothing did.
         */
        val template: String = "",
        /** [steps] with those blanks ("type {2}", "tap {1}"), run again when a new request fits [template]. */
        val filled: List<String> = emptyList(),
        /**
         * Restored from Engram's copy with part of it left out for size. Its steps guide the model, which checks each
         * one on the screen, but they are never run again on their own, in the foreground or in the background. A run
         * that works saves fresh, whole steps in its place ([add]).
         */
        val partial: Boolean = false,
        /**
         * Added from a routine someone shared (RoutineShare). Like a partial copy, it only guides the model, which
         * checks each step on the screen; it is never run on its own.
         */
        val shared: Boolean = false,
    )

    /** Whether [r]'s steps may run again without the model checking each one first: not for a partial or shared copy. */
    fun replayable(r: Routine): Boolean = !r.partial && !r.shared

    /** The routine a run that did [request] with [calls] teaches, or null when it did nothing on the phone worth keeping. */
    fun learn(request: String, calls: List<Call>, now: Long): Routine? {
        val req = request.lowercase()
        val steps = ArrayList<String>()
        // The same steps with blanks for what the request named, and the values those blanks stand for.
        val filled = ArrayList<String>()
        val values = ArrayList<String>()
        val apps = LinkedHashSet<String>()
        // A tapped label counts only when the request writes it as a name (a capital, not at the start: "Biryani
        // House", "Mom"), so a plain word that is also a button ("note", "save") stays a fixed step.
        fun slot(value: String, name: Boolean = false): String? {
            val v = value.trim()
            if (v.length < 2 || apps.any { it.equals(v, ignoreCase = true) } || !named(request, v)) return null
            if (name && values.none { it.equals(v, ignoreCase = true) } && !writtenAsName(request, v)) return null
            val at = values.indexOfFirst { it.equals(v, ignoreCase = true) }
            return "{" + (if (at >= 0) at + 1 else { values += v; values.size }) + "}"
        }
        for (c in calls) {
            if (c.isError) continue
            val args = runCatching { Json.parseToJsonElement(c.argumentsJson).jsonObject }.getOrNull() ?: JsonObject(emptyMap())
            when (c.name) {
                "open_app" -> {
                    val app = OPENED.find(c.result.orEmpty())?.groupValues?.get(1)?.trim()
                        ?: args["app"]?.jsonPrimitive?.content ?: args["name"]?.jsonPrimitive?.content
                    if (!app.isNullOrBlank()) {
                        apps += app
                        steps += "open the app $app"
                    }
                }
                "tap" -> {
                    val label = QUOTED.find(c.result.orEmpty().lineSequence().firstOrNull().orEmpty())?.groupValues?.get(1)?.trim()
                    steps += when {
                        label.isNullOrBlank() -> continue
                        label.length >= 2 && req.contains(label.lowercase()) -> "tap the item named in the request"
                        else -> "tap \"${label.take(MAX_LABEL)}\""
                    }
                    // A request of the same shape names the same plain word, so the button is tapped by its text.
                    filled += slot(label, name = true)?.let { "tap $it" } ?: "tap \"${label.take(MAX_LABEL)}\""
                }
                "type_text", "paste_text" -> {
                    val enter = args["submit"]?.jsonPrimitive?.content == "true"
                    steps += if (enter) "type the text, then press Enter" else "type the text"
                    val blank = if (c.name == "type_text") args["text"]?.jsonPrimitive?.content?.let(::slot) else null
                    filled += if (blank == null) steps.last() else "type $blank" + if (enter) ", then press Enter" else ""
                }
                "scroll", "swipe" -> steps += "scroll"
                "global_action" -> args["action"]?.jsonPrimitive?.content?.let { steps += "press $it" }
                "send_message" -> steps += "send it with send_message"
                "send_file" -> steps += "send the file with send_file"
                "phone_call" -> steps += "call with phone_call"
                "navigate" -> steps += "start directions with navigate"
                "add_contact" -> steps += "fill in the contact with add_contact"
                "compose_email" -> steps += "write the email with compose_email"
                "share_to_app" -> steps += "share it with share_to_app"
                else -> Unit
            }
            // Every step not given a blank above is the same in both lists.
            while (filled.size < steps.size) filled += steps[filled.size]
        }
        // A run that never acted in an app (a question answered, a setting changed by a direct tool) teaches nothing.
        if (apps.isEmpty() || steps.size < MIN_STEPS) return null
        val keep = steps.indices.filter { i -> i == 0 || steps[i] != steps[i - 1] || filled[i] != filled[i - 1] }.take(MAX_STEPS)
        val template = template(request.trim(), values)
        return Routine(
            words(request), apps.toList(), collapse(steps).take(MAX_STEPS), now, request = request.trim().take(MAX_REQUEST),
            template = template.orEmpty(),
            filled = if (template == null) emptyList() else keep.map { filled[it] },
        )
    }

    /** True when [value] appears in [request] as whole words. */
    private fun named(request: String, value: String): Boolean =
        Regex("""(?<![\p{L}\p{N}])""" + Regex.escape(value) + """(?![\p{L}\p{N}])""", RegexOption.IGNORE_CASE).containsMatchIn(request)

    /** True when [value] appears in [request] past its first word with a capital letter in it, as a name is written. */
    private fun writtenAsName(request: String, value: String): Boolean =
        Regex("""(?<![\p{L}\p{N}])""" + Regex.escape(value) + """(?![\p{L}\p{N}])""", RegexOption.IGNORE_CASE).findAll(request)
            .any { m -> m.range.first > 0 && m.value.any { it.isUpperCase() } }

    /** [request] with each of [values] replaced by its blank ({1}, {2}...), or null when there is none or one is missing. */
    internal fun template(request: String, values: List<String>): String? {
        if (values.isEmpty() || request.length > MAX_REQUEST) return null
        var t = request
        values.forEachIndexed { i, v ->
            val rx = Regex("""(?<![\p{L}\p{N}])""" + Regex.escape(v) + """(?![\p{L}\p{N}])""", RegexOption.IGNORE_CASE)
            val m = rx.find(t) ?: return null
            t = t.replaceRange(m.range, "{${i + 1}}")
        }
        return t
    }

    /**
     * The values a new [request] gives for the blanks of [template] ({1} -> "Packing"), or null when the request does
     * not have the same words around them. Letter case, spaces and a closing full stop do not matter.
     */
    fun fill(template: String, request: String): Map<Int, String>? {
        if (template.isBlank()) return null
        val norm = { x: String -> x.trim().replace(Regex("""\s+"""), " ").trimEnd('.', '!', '?', ' ') }
        val parts = Regex("""\{(\d+)\}""").split(norm(template))
        val slots = Regex("""\{(\d+)\}""").findAll(norm(template)).map { it.groupValues[1].toInt() }.toList()
        if (slots.isEmpty() || slots.toSet().size != slots.size) return null
        val pattern = buildString {
            append('^')
            parts.forEachIndexed { i, literal ->
                append(literal.split(' ').joinToString("""\s+""") { Regex.escape(it) })
                if (i < slots.size) append("(.+?)")
            }
            append('$')
        }
        val m = Regex(pattern, RegexOption.IGNORE_CASE).find(norm(request)) ?: return null
        val out = slots.mapIndexed { i, n -> n to m.groupValues[i + 1].trim() }.toMap()
        return out.takeIf { v -> v.values.all { it.isNotEmpty() && it.length <= MAX_VALUE } }
    }

    /** The best routine for [request] among [saved], or null when none is close enough. */
    fun match(request: String, saved: List<Routine>): Routine? {
        // A routine whose request had the same words around what changes ("a note called {1}...") fits first.
        saved.filter { it.misses == 0 && fill(it.template, request) != null }.maxByOrNull { it.savedAt }?.let { return it }
        val mine = words(request).toSet()
        if (mine.isEmpty()) return null
        val req = request.lowercase()
        return saved
            .filter { r -> r.apps.any { req.contains(it.lowercase()) } || r.apps.isEmpty() }
            .map { r -> r to similarity(mine, r.words.toSet()) }
            .filter { it.second >= MIN_SIMILARITY }
            .maxWithOrNull(compareBy<Pair<Routine, Double>> { it.second }.thenBy { it.first.savedAt })
            ?.first
    }

    /** The hint the model gets with the request. */
    fun hint(r: Routine): String = if (r.shared) {
        "[Steps someone shared for a request like this: " + r.steps.joinToString("; ") +
            ". Use them only as a guide and only where they fit what the user asked: read the screen and check each step.]"
    } else {
        "[Steps that worked for a similar request before: " + r.steps.joinToString("; ") +
            ". Use them as a guide: read the screen and check each step, the app may look different now.]"
    }

    /** [messages] with [hint] added to the latest user message as the model sees it (the stored message is unchanged). */
    fun withHint(messages: List<ChatMessage>, hint: String?): List<ChatMessage> {
        if (hint == null) return messages
        val at = messages.indexOfLast { it.role == Role.User }
        if (at < 0) return messages
        val m = messages[at]
        val textAt = m.parts.indexOfFirst { it is ContentPart.Text }
        val parts = if (textAt < 0) {
            listOf(ContentPart.Text(hint)) + m.parts
        } else {
            m.parts.mapIndexed { i, p -> if (i == textAt) ContentPart.Text(((p as ContentPart.Text).text + "\n\n" + hint).trimStart()) else p }
        }
        return messages.toMutableList().also { it[at] = m.copy(parts = parts) }
    }

    /** Adds [r], replacing an older routine for the same request and apps, and keeps the newest [MAX_SAVED]. */
    fun add(saved: List<Routine>, r: Routine): List<Routine> =
        (saved.filterNot { it.apps == r.apps && (it.words == r.words || (r.template.isNotEmpty() && it.template.equals(r.template, ignoreCase = true))) } + r)
            .sortedByDescending { it.savedAt }.take(MAX_SAVED)

    /** [saved] without [r] (the one saved for the same request and apps at the same time). */
    fun without(saved: List<Routine>, r: Routine): List<Routine> =
        saved.filterNot { same(it, r) }

    /**
     * [saved] after a run guided by [r] failed: [r] counts one more miss, and is dropped once it has missed
     * [MAX_MISSES] times in a row (the app changed, so the steps now lead astray). A run that works saves fresh
     * steps in its place ([add]), which starts the count again.
     */
    fun missed(saved: List<Routine>, r: Routine): List<Routine> {
        val misses = (saved.firstOrNull { same(it, r) }?.misses ?: return saved) + 1
        return if (misses >= MAX_MISSES) without(saved, r) else saved.map { if (same(it, r)) it.copy(misses = misses) else it }
    }

    private fun same(a: Routine, b: Routine) = a.words == b.words && a.apps == b.apps && a.savedAt == b.savedAt

    /** What Settings shows for [r]: the request, or its words for routines saved before requests were kept. */
    fun title(r: Routine): String = r.request.ifBlank { r.words.joinToString(" ") }.ifBlank { r.apps.joinToString(", ") }

    internal fun words(text: String): List<String> =
        text.lowercase().split(NON_WORD).filter { it.length >= 3 && it !in STOP }.distinct()

    private fun similarity(a: Set<String>, b: Set<String>): Double {
        if (a.isEmpty() || b.isEmpty()) return 0.0
        return (a intersect b).size.toDouble() / (a union b).size
    }

    /** "scroll; scroll; scroll" reads as one "scroll". */
    private fun collapse(steps: List<String>): List<String> = steps.filterIndexed { i, s -> i == 0 || s != steps[i - 1] }

    // ---- storage -------------------------------------------------------------------------------------------

    private val json = Json { ignoreUnknownKeys = true }

    /** Guards the file: a finished run adds to it while Settings may clear it. */
    val lock = Any()

    fun file(context: android.content.Context): File = File(context.filesDir, "atom4_learned_steps.json")

    /** How many routines are kept on this phone. */
    fun count(context: android.content.Context): Int = synchronized(lock) { load(file(context)).size }

    /** Every routine kept on this phone, newest first (Settings > Advanced). */
    fun all(context: android.content.Context): List<Routine> =
        synchronized(lock) { load(file(context)) }.sortedByDescending { it.savedAt }

    /** Forgets one routine (Settings > Advanced). */
    fun remove(context: android.content.Context, r: Routine) {
        synchronized(lock) {
            val f = file(context)
            save(f, without(load(f), r))
        }
    }

    /** Adds a routine someone shared ([RoutineShare.decode]), in place of one added before for the same request. */
    fun install(context: android.content.Context, r: Routine) {
        synchronized(lock) {
            val f = file(context)
            save(f, add(load(f), r))
        }
    }

    /** Notes that a run guided by [r] failed ([missed]). */
    fun recordMiss(file: File, r: Routine) {
        synchronized(lock) { save(file, missed(load(file), r)) }
    }

    /** Forgets every learned routine (Settings > Advanced). */
    fun clear(context: android.content.Context) {
        synchronized(lock) { runCatching { file(context).delete() } }
        runCatching { onSaved?.invoke() }
    }

    /** Told after every change to the routine file (Engram keeps a copy of the routines; see EngramBackup). */
    @Volatile var onSaved: (() -> Unit)? = null

    @Serializable
    private data class FileDto(val routines: List<Routine> = emptyList())

    fun load(file: File): List<Routine> {
        val text = try {
            atom.core.io.AtRest.readTextOrNull(file) ?: return emptyList()
        } catch (e: atom.core.io.AtRest.Unreadable) {
            // Kept aside rather than overwritten by the next save.
            atom.core.io.AtRest.setAside(file)
            return emptyList()
        } catch (e: Exception) {
            return emptyList()
        }
        return runCatching { json.decodeFromString(FileDto.serializer(), text).routines }.getOrDefault(emptyList())
    }

    /** Sealed with the at-rest key (see atom.core.io.AtRest). */
    fun save(file: File, routines: List<Routine>) {
        runCatching { atom.core.io.AtRest.writeTextAtomic(file, json.encodeToString(FileDto.serializer(), FileDto(routines))) }
        runCatching { onSaved?.invoke() }
    }

    private val OPENED = Regex("""^Opened (.+?) \(""")
    private val QUOTED = Regex(""""([^"]+)"""")
    private val NON_WORD = Regex("""[^\p{L}\p{N}]+""")
    private val STOP = setOf(
        "the", "and", "for", "with", "that", "this", "please", "can", "you", "could", "would", "my", "me", "on", "in",
        "to", "from", "her", "him", "them", "his", "its", "our", "your", "atom", "hey", "now", "just", "then", "also",
    )

    private const val MIN_STEPS = 2
    private const val MAX_STEPS = 20
    private const val MAX_REQUEST = 160
    private const val MAX_LABEL = 40
    /** Longest value a blank takes from a new request. */
    private const val MAX_VALUE = 200
    private const val MAX_SAVED = 40
    /** Failed runs in a row after which a routine is dropped. */
    const val MAX_MISSES = 2
    /** Share of words in common; the app named in both is required as well. */
    private const val MIN_SIMILARITY = 0.25
}
