package atom.device.screen

import java.util.Locale

/**
 * A tap on a hang-up button during a task. A small model started the call it was asked for, then tapped "End call"
 * on it (phone test zq, run 51143376983), so the user's call was gone. During a task such a tap is refused
 * ([refusal]) unless the user's own words ask to end, hang up, decline or reject the call. Outside a task (no words),
 * it runs. Pure, so it is unit-tested.
 */
internal object HangUp {
    const val NOTE = atom.core.agent.Verification.HANG_UP_NOTE

    /** Labels of hang-up buttons; "End" alone only in a phone app, where it means the call. */
    private val WORDS = setOf("end call", "hang up", "hangup", "end the call", "disconnect", "disconnect call", "end this call")
    private val PHONE_APP = Regex("""dialer|incallui|telecom|\.phone\b|contacts""")

    /** The user's words that ask to end a call: "hang up after it rings", "end the call", "decline it". */
    private val ASKS_TO_END = Regex(
        """\b(?:hang\s*(?:it\s+|the\s+call\s+)?up|hangup|end\s+(?:the\s+|this\s+|my\s+|that\s+)?call|disconnect|cut\s+(?:the\s+|this\s+)?call|decline|reject|stop\s+(?:the\s+|this\s+)?call)\b""",
        RegexOption.IGNORE_CASE,
    )

    /** Whether [label] names a hang-up button, in the app [pkg] (may be blank). */
    fun ends(label: String?, pkg: String?): Boolean {
        val t = label?.trim()?.lowercase(Locale.ROOT)?.replace(Regex("[^\\p{L}\\p{N}]+"), " ")?.trim() ?: return false
        if (t.isEmpty() || t.length > 24) return false
        return t in WORDS || (t == "end" && pkg != null && PHONE_APP.containsMatchIn(pkg.lowercase(Locale.ROOT)))
    }

    fun asksToEnd(userWords: String): Boolean = ASKS_TO_END.containsMatchIn(userWords)

    /** [NOTE] when a tap on [labels] in [pkg] would hang up and [userWords] (a task's request) do not ask for it. */
    fun refusal(labels: List<String>, pkg: String?, userWords: String?): String? {
        if (userWords == null || labels.none { ends(it, pkg) }) return null
        return if (asksToEnd(userWords)) null else NOTE
    }
}
