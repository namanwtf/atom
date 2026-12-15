package atom.core.tool

/**
 * One-time codes found in texts and notifications, kept on the phone so the model never sees the digits. A tool that
 * finds a code shows the model a stand-in such as `{code:1}`. type_text and paste_text swap the stand-in for the
 * digits only at the moment they type, and hide the digits again in what they read back. A code is forgotten
 * [KEEP_MS] after it was found.
 */
object OneTimeCodes {
    const val KEEP_MS = 15 * 60_000L
    private const val MAX = 20

    private class Held(val n: Int, val code: String, val at: Long)

    private val held = ArrayList<Held>()
    private var next = 1

    /** The clock; tests replace it. */
    @Volatile var clock: () -> Long = System::currentTimeMillis

    // Both braces escaped: Android's regex engine (ICU) rejects a bare "}", although the JVM accepts it.
    private val TOKEN = Regex("""\{code:(\d+)\}""")

    fun token(n: Int) = "{code:$n}"

    fun hasToken(text: String) = TOKEN.containsMatchIn(text)

    /** The stand-in for [code]; the same code found again gets the same stand-in. */
    @Synchronized
    fun hold(code: String): String {
        prune()
        held.firstOrNull { it.code == code }?.let { return token(it.n) }
        val h = Held(next++, code, clock())
        held += h
        while (held.size > MAX) held.removeAt(0)
        return token(h.n)
    }

    /**
     * [text] with each stand-in replaced by its code. A stand-in that is unknown or older than [KEEP_MS] is refused
     * with a message the model can act on, so a stale code is never typed.
     */
    @Synchronized
    fun fill(text: String): String {
        if (!hasToken(text)) return text
        prune()
        return TOKEN.replace(text) { m ->
            val n = m.groupValues[1].toInt()
            held.firstOrNull { it.n == n }?.code
                ?: throw ToolArgumentException("${m.value} has expired or was never found. Look the code up again (sms_verification_code), then type the new stand-in.")
        }
    }

    /** [text] with every held code replaced by its stand-in, e.g. a field read back after typing. */
    @Synchronized
    fun hide(text: String): String {
        var out = text
        for (h in held) {
            if (!out.contains(h.code)) continue
            // Whole numbers only: a phone number that happens to contain the digits stays as it is.
            out = Regex("(?<!\\d)" + h.code + "(?!\\d)").replace(out, Regex.escapeReplacement(token(h.n)))
        }
        return out
    }

    @Synchronized
    fun clear() {
        held.clear()
        next = 1
    }

    private fun prune() {
        val now = clock()
        held.removeAll { now - it.at > KEEP_MS }
    }
}
