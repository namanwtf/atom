package atom.core.agent

/**
 * Quotes in an answer about the phone's own data must come from what was read. A small model read the notifications
 * and still answered "WhatsApp, saying "I'm on my way"": the example message in its instructions, not the phone. When
 * a tool that reads personal data ran this turn and the answer quotes text found in no tool result and no user
 * message of the run, the model is sent back once with the newest item it read. Pure, so it is unit-tested.
 */
object GroundedQuotes {
    /** Tools that read the user's own data (messages, notifications, calendar...). */
    val READS = setOf(
        "notifications_current", "notification_history", "sms_search", "call_log_search", "calendar_search",
        "contacts_search", "read_item", "get_clipboard", "clipboard_history",
    )

    private val QUOTE = Regex("\"([^\"\\n]{2,300})\"|“([^”\\n]{2,300})”")

    /** The quotes in [answer] that appear in none of [sources]; empty when every quote is found or there is none. */
    fun ungrounded(answer: String, sources: List<String>): List<String> {
        val quotes = QUOTE.findAll(answer).map { m -> m.groupValues[1].ifEmpty { m.groupValues[2] } }.toList()
        if (quotes.isEmpty()) return emptyList()
        val haystack = sources.map(::norm)
        return quotes.filter { q -> norm(q).let { n -> n.length >= 3 && haystack.none { n in it } } }
    }

    /** The first item of a read result: the line after a "3 notifications:" header, at most 200 characters. */
    fun newest(result: String): String? =
        result.lineSequence().map { it.trim() }.filter { it.isNotEmpty() && !it.endsWith(":") }.firstOrNull()?.take(200)

    fun note(quotes: List<String>, newest: String?): String =
        "Your reply quotes text that is not in anything you read: ${quotes.joinToString(", ") { "\"$it\"" }}. Answer only " +
            "from what the tools returned this turn, quoting their words exactly, and never use examples from your " +
            "instructions." + (newest?.let { " The newest item you read: $it" } ?: "")

    private fun norm(s: String): String = s.lowercase()
        .replace(Regex("[‘’ʼ`]"), "'")
        .replace(Regex("[“”]"), "\"")
        .replace(Regex("[—–]"), "-")
        .replace(Regex("\\s+"), " ")
        .trim()
        .trim('.', ',', '!', '?', ';', ':', ' ')
}
