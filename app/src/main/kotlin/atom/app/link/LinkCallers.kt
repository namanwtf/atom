package atom.app.link

import android.content.Context
import android.content.pm.PackageManager
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.security.MessageDigest

/**
 * Which apps may use ATOM's AI over Cosmos Link, as the person decided, and the log of every call (never its content).
 * A caller is its package and the SHA-256 of its signing certificate, read from the system for the calling UID on every
 * call. An app of the suite is pinned by both; an app that carries a pinned package name with another key is not that
 * app and is refused outright. Every other app is asked about once, in ATOM ([LinkApprovalActivity]).
 */
internal object LinkCallers {
    data class Caller(val pkg: String, val cert: String, val label: String) {
        val key get() = "$pkg:$cert"
    }

    /** The apps of the suite ATOM knows, by package, with the fingerprint of their release key. */
    val PINNED: Map<String, Set<String>> = mapOf(
        "io.github.namanwtf.engram" to setOf("018FCE92EF291FA6B6E2F71EEF83868C16BB8CEBAB48089DCFB0FB5F38719858"),
    )

    @Serializable
    data class Pending(val pkg: String, val cert: String, val label: String, val at: Long)

    @Serializable
    data class Row(
        val at: Long,
        val pkg: String,
        val task: String,
        val items: Int,
        val chars: Int,
        val model: String? = null,
        val where: String? = null,
        val result: String,
        /** For a file read (ai.read_text): the file's size in bytes. */
        val bytes: Long? = null,
    )

    private const val PREFS = "atom4_link"
    private const val PENDING = "pending"
    private const val LOG = "log"
    private const val LOG_ROWS = 200
    /** A request waits this long for the person to decide in ATOM before the caller must ask again. */
    private const val PENDING_MS = 10 * 60_000L
    private val json = Json { ignoreUnknownKeys = true }
    private val lock = Any()

    private fun prefs(context: Context) = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** The one app behind [uid], or null when it cannot be told (several packages share it, or a certificate cannot be read). */
    fun identify(context: Context, uid: Int): Caller? {
        val pm = context.packageManager
        val pkg = pm.getPackagesForUid(uid)?.singleOrNull() ?: return null
        val cert = certificate(pm, pkg) ?: return null
        val label = runCatching { pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString() }.getOrDefault(pkg)
        return Caller(pkg, cert, label)
    }

    fun certificate(pm: PackageManager, pkg: String): String? = runCatching {
        val signers = pm.getPackageInfo(pkg, PackageManager.GET_SIGNING_CERTIFICATES).signingInfo?.apkContentsSigners
        val one = signers?.singleOrNull() ?: return null
        hex(MessageDigest.getInstance("SHA-256").digest(one.toByteArray()))
    }.getOrNull()

    fun hex(bytes: ByteArray): String = bytes.joinToString("") { "%02X".format(it) }

    /** True for an app that carries a pinned package name without that app's key: it is not the real app. */
    fun impostor(c: Caller): Boolean = PINNED[c.pkg]?.let { c.cert !in it } == true

    fun pinned(c: Caller): Boolean = PINNED[c.pkg]?.contains(c.cert) == true

    /** Throws the contract's refusal unless the person allowed [c]; an undecided caller is remembered for the question. */
    fun check(context: Context, c: Caller?) {
        if (c == null || impostor(c)) throw CosmosAi.notAllowed()
        val p = prefs(context)
        when (p.getString("decision:" + c.key, null)) {
            "allowed" -> return
            "refused" -> throw CosmosAi.notAllowed()
            "off" -> throw CosmosAi.userDisabled()
        }
        synchronized(lock) {
            p.edit().putString(PENDING, json.encodeToString(Pending(c.pkg, c.cert, c.label, System.currentTimeMillis()))).apply()
        }
        throw CosmosAi.approvalRequired()
    }

    /** The app that asked most recently and is waiting for the person, if it asked in the last few minutes. */
    fun pending(context: Context): Pending? = prefs(context).getString(PENDING, null)
        ?.let { runCatching { json.decodeFromString<Pending>(it) }.getOrNull() }
        ?.takeIf { System.currentTimeMillis() - it.at < PENDING_MS }

    fun decide(context: Context, pkg: String, cert: String, allowed: Boolean) {
        val p = prefs(context)
        p.edit().putString("decision:$pkg:$cert", if (allowed) "allowed" else "refused").remove(PENDING).apply()
    }

    /** Turns an allowed app off or on again later. */
    fun setEnabled(context: Context, key: String, on: Boolean) {
        prefs(context).edit().putString("decision:$key", if (on) "allowed" else "off").apply()
    }

    /** Every app the person decided about: its key and whether it may use ATOM's AI now. */
    fun decided(context: Context): List<Pair<String, Boolean>> = prefs(context).all
        .filterKeys { it.startsWith("decision:") }
        .map { (k, v) -> k.removePrefix("decision:") to (v == "allowed") }
        .sortedBy { it.first }

    fun record(context: Context, pkg: String, s: CosmosAi.Served) {
        val row = Row(System.currentTimeMillis(), pkg, s.task, s.items, s.chars, s.model, s.onDevice?.let { if (it) "on_device" else "cloud" }, s.result, s.bytes)
        synchronized(lock) {
            val p = prefs(context)
            val rows = (listOf(row) + log(context)).take(LOG_ROWS)
            p.edit().putString(LOG, json.encodeToString(rows)).apply()
        }
    }

    /** The newest calls first. */
    fun log(context: Context): List<Row> = prefs(context).getString(LOG, null)
        ?.let { runCatching { json.decodeFromString<List<Row>>(it) }.getOrNull() }
        .orEmpty()
}
