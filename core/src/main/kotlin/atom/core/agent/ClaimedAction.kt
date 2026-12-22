package atom.core.agent

/**
 * A small model sometimes answers "I have set a 5-minute timer" after only reading the alarms: nothing was set, yet
 * the user is told it was. When the answer says a timer, an alarm, a message, a call or a calendar event is done and
 * no tool that does it ran in the turn, the model is sent back once to make the call; claimed again after that, the
 * answer says plainly that it did not happen ([honest]). Only tools that do the thing count: reading the alarms
 * (alarms_and_timers) never sets a timer. Questions ("Shall I set a timer?") and "couldn't" do not count. Pure, so it
 * is unit-tested.
 */
object ClaimedAction {
    private const val I = """\bI(?:'ve| have)?\s+(?:just\s+|now\s+|also\s+|successfully\s+)?"""
    private const val A = """(?:a|an|the|your)?\s*(?:[\w:.-]+\s+){0,3}"""
    private const val DONE = """(?:has been|have been|is now|is|was)\s+(?:successfully\s+)?"""

    private class Claim(val pattern: Regex, val tools: List<String>)

    private fun claim(vararg patterns: String, tools: List<String>) =
        Claim(Regex(patterns.joinToString("|"), RegexOption.IGNORE_CASE), tools)

    private val CLAIMS = listOf(
        claim("${I}(?:set|started|created)\\s+(?:up\\s+)?${A}timer\\b", "\\btimer\\b[^.!?\\n]{0,40}\\b${DONE}(?:set|started|running)\\b", tools = listOf("set_timer")),
        claim("${I}(?:set|created|scheduled)\\s+(?:up\\s+)?${A}alarm\\b", "\\balarm\\b[^.!?\\n]{0,40}\\b${DONE}set\\b", tools = listOf("set_alarm", "change_alarm")),
        claim("${I}(?:sent|texted)\\b", "\\b(?:message|text|sms)\\b[^.!?\\n]{0,40}\\b${DONE}sent\\b", tools = listOf("send_message", "reply_to_notification", "share_to_app")),
        claim("${I}(?:called|dialed|dialled)\\b", "\\bcall\\b[^.!?\\n]{0,40}\\b${DONE}(?:placed|started|made)\\b", tools = listOf("phone_call")),
        claim("${I}(?:added|created|scheduled|put)\\s+${A}(?:event|meeting|appointment)\\b", "\\b(?:event|meeting|appointment)\\b[^.!?\\n]{0,40}\\b${DONE}(?:added|created|scheduled)\\b", tools = listOf("calendar_create", "calendar_update")),
    )

    private val SENTENCE_END = Regex("(?<=[.!?])\\s+|\\n+")
    private val NOT_DONE = Regex("""\b(?:not|never|couldn't|could not|can't|cannot|unable|failed|didn't|did not|won't)\b""", RegexOption.IGNORE_CASE)

    /**
     * The tool to call when [answer] says something is done that only a tool in [offered] does, and none of those
     * ran ([ran]); null otherwise.
     */
    fun unrun(answer: String, offered: Set<String>, ran: Set<String>): String? {
        val sentences = answer.split(SENTENCE_END).map { it.trim() }.filter { it.isNotEmpty() && !it.endsWith("?") && !NOT_DONE.containsMatchIn(it) }
        for (c in CLAIMS) {
            val tool = c.tools.firstOrNull { it in offered } ?: continue
            if (c.tools.any { it in ran }) continue
            if (sentences.any { c.pattern.containsMatchIn(it) }) return tool
        }
        return null
    }

    /** What [tool] does, in the user's words ("set the timer"), for [honest]. */
    private val DOES = mapOf(
        "set_timer" to "set the timer",
        "set_alarm" to "set the alarm",
        "change_alarm" to "change the alarm",
        "send_message" to "send the message",
        "reply_to_notification" to "send the reply",
        "share_to_app" to "share it",
        "phone_call" to "start the call",
        "calendar_create" to "add the event",
        "calendar_update" to "change the event",
    )

    /**
     * The answer that replaces a claim the model made again after it was sent back once ([note]): the action did not
     * happen, so the user is told so instead of being told it is done.
     */
    fun honest(tool: String): String {
        val what = DOES[tool] ?: "do that"
        val verb = if (tool in CLOCK) "set" else "do"
        return "I didn't manage to $what. Please try again, or tell me exactly what to $verb."
    }

    private val CLOCK = setOf("set_timer", "set_alarm", "change_alarm")

    fun note(tool: String): String =
        "Your reply says this is done, but $tool did not run in this turn, so it has not happened. Call $tool now with " +
            "the details from the request. Then tell the user in one plain sentence what the tool reported."
}
