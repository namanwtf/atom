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
    /** A promise of the same ("I will schedule a reminder"), which a small model writes and then ends the turn. */
    private const val WILL = """\bI(?:'ll| will| am going to|'m going to)\s+(?:now\s+|just\s+|also\s+|go ahead and\s+)?"""
    private const val WILL_BE = """(?:has been|have been|is now|is|was|will be|will now be)\s+(?:successfully\s+)?"""

    /** [done] says it happened; [will] promises it, and counts only in a sentence that does not wait for the user. */
    private class Claim(val done: Regex, val will: Regex, val tools: List<String>)

    private fun claim(vararg done: String, will: String, tools: List<String>) =
        Claim(Regex(done.joinToString("|"), RegexOption.IGNORE_CASE), Regex(will, RegexOption.IGNORE_CASE), tools)

    private val CLAIMS = listOf(
        claim(
            "${I}(?:set|started|created)\\s+(?:up\\s+)?${A}timer\\b", "\\btimer\\b[^.!?\\n]{0,40}\\b${DONE}(?:set|started|running)\\b",
            will = "${WILL}(?:set|start|create)\\s+(?:up\\s+)?${A}timer\\b",
            tools = listOf("set_timer"),
        ),
        claim(
            "${I}(?:set|created|scheduled)\\s+(?:up\\s+)?${A}alarm\\b", "\\balarm\\b[^.!?\\n]{0,40}\\b${DONE}set\\b",
            will = "${WILL}(?:set|create|schedule)\\s+(?:up\\s+)?${A}alarm\\b",
            tools = listOf("set_alarm", "change_alarm"),
        ),
        claim(
            "${I}(?:sent|texted)\\b", "\\b(?:message|text|sms)\\b[^.!?\\n]{0,40}\\b${DONE}sent\\b",
            will = "${WILL}(?:send|text)\\b",
            tools = listOf("send_message", "reply_to_notification", "share_to_app"),
        ),
        claim(
            "${I}(?:called|dialed|dialled)\\b", "\\bcall\\b[^.!?\\n]{0,40}\\b${DONE}(?:placed|started|made)\\b",
            will = "${WILL}(?:call|dial|ring)\\s+(?!you\\b)",
            tools = listOf("phone_call"),
        ),
        claim(
            "${I}(?:added|created|scheduled|put)\\s+${A}(?:event|meeting|appointment)\\b", "\\b(?:event|meeting|appointment)\\b[^.!?\\n]{0,40}\\b${DONE}(?:added|created|scheduled)\\b",
            will = "${WILL}(?:add|create|schedule|put)\\s+${A}(?:event|meeting|appointment)\\b",
            tools = listOf("calendar_create", "calendar_update"),
        ),
        // A reminder or a scheduled task: "I will schedule a reminder … Here is the task I will create … This task will be
        // created" with no call at all (comparison run 53031175063, new app, "Every day at 9am remind me to drink water").
        // An alarm, a timer or a calendar event that ran counts as the reminder too.
        claim(
            "${I}(?:set|created|scheduled|added)\\s+(?:up\\s+)?${A}(?:reminder|scheduled task|automation|routine)\\b",
            "\\b(?:reminder|scheduled task|automation|routine)\\b[^.!?\\n]{0,40}\\b${WILL_BE}(?:set|created|scheduled|added)\\b",
            "\\bthe (?:task|reminder) I(?:'ll| will) (?:create|set up|schedule)\\b",
            will = "${WILL}(?:set|create|schedule|add)\\s+(?:up\\s+)?${A}(?:reminder|scheduled task|automation|routine)\\b",
            tools = listOf("scheduled_task_create", "automation_create", "set_alarm", "set_timer", "calendar_create"),
        ),
    )

    private val SENTENCE_END = Regex("(?<=[.!?])\\s+|\\n+")
    /** A step that waits for the user ("I'll send it once you confirm"): left to the user, not a missed call. */
    private val WAITS = Regex("""\b(?:once you|if you|after you|when you|as soon as you|confirm|let me know)\b""", RegexOption.IGNORE_CASE)
    private val NOT_DONE = Regex("""\b(?:not|never|couldn't|could not|can't|cannot|unable|failed|didn't|did not|won't)\b""", RegexOption.IGNORE_CASE)

    /**
     * The tool to call when [answer] says something is done that only a tool in [offered] does, and none of those
     * ran ([ran]); null otherwise.
     */
    fun unrun(answer: String, offered: Set<String>, ran: Set<String>): String? {
        val sentences = answer.split(SENTENCE_END).map { it.trim() }.filter { it.isNotEmpty() && !it.endsWith("?") && !NOT_DONE.containsMatchIn(it) }
        val promises = sentences.filterNot { WAITS.containsMatchIn(it) }
        for (c in CLAIMS) {
            val tool = c.tools.firstOrNull { it in offered } ?: continue
            if (c.tools.any { it in ran }) continue
            if (sentences.any { c.done.containsMatchIn(it) } || promises.any { c.will.containsMatchIn(it) }) return tool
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
        "scheduled_task_create" to "set up the reminder",
        "automation_create" to "set up the automation",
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

    /**
     * The arguments ATOM calls [tool] with itself when the model claimed it twice and the user's own words in [request]
     * say exactly what to set: "a timer for 5 minutes", "5-minute timer" ({"seconds":300}); "alarm at 7:30", "wake me
     * at 6" ({"hour":7,"minute":30}). Only set_timer and set_alarm, and only one plain time or length: two of them, a
     * repeat ("every day"), a time with no am/pm or minutes that is not a wake-up ("alarm at 7"), or none gives null.
     */
    fun ownArgs(tool: String, request: String?): String? {
        val words = request?.let(::ownWords)?.takeIf { it.isNotBlank() } ?: return null
        return when (tool) {
            "set_timer" -> timerSeconds(words)?.let { """{"seconds":$it}""" }
            "set_alarm" -> alarmTime(words)?.let { (h, m) -> """{"hour":$h,"minute":$m}""" }
            else -> null
        }
    }

    /** Tools whose exact call ATOM's own redirect, returned by another tool as an error, spells out. */
    private val REDIRECTED = mapOf("scheduled_task_create" to setOf("automation_create"))

    /**
     * The arguments ATOM calls [tool] with itself when the model claimed it twice after ATOM's own redirect told it the
     * exact call: automation_create answered "This is a reminder at a time … Call scheduled_task_create now with these
     * arguments: {…}", and the model then said twice that the reminder will be created without calling it (phone test
     * e, run 53101733413 and its rerun). [results] are the run's tool results by tool name; only the redirecting tool's
     * own results count, so text a page or a message merely shows never does. Null when there is no such redirect.
     */
    fun redirectArgs(tool: String, results: List<Pair<String, String>>): String? {
        val from = REDIRECTED[tool] ?: return null
        val marker = "Call $tool now with these arguments: "
        val text = results.lastOrNull { (name, text) -> name in from && marker in text }?.second ?: return null
        return objectAt(text, text.indexOf(marker) + marker.length)
    }

    /** The JSON object that starts at [start] in [text], or null when none does or it does not parse. */
    internal fun objectAt(text: String, start: Int): String? {
        if (start !in text.indices || text[start] != '{') return null
        var depth = 0
        var quoted = false
        var escaped = false
        for (i in start until text.length) {
            val c = text[i]
            when {
                escaped -> escaped = false
                quoted && c == '\\' -> escaped = true
                c == '"' -> quoted = !quoted
                quoted -> Unit
                c == '{' -> depth++
                c == '}' -> if (--depth == 0) {
                    val json = text.substring(start, i + 1)
                    return json.takeIf { runCatching { kotlinx.serialization.json.Json.parseToJsonElement(it) is kotlinx.serialization.json.JsonObject }.getOrDefault(false) }
                }
            }
        }
        return null
    }

    private val CREATED = Regex("""^Created "(.+?)" \((.+?)\)""")

    /** The answer after ATOM set [tool] itself with [args] and the clock app reported [result] ([resultError]: it failed). */
    fun answerFrom(tool: String, args: String, result: String, resultError: Boolean): String {
        if (resultError) return honest(tool)
        // "the user needs to tap Save (unconfirmed)": the clock app's own words say what is left.
        if (UNCONFIRMED.containsMatchIn(result)) return result.trim()
        return when (tool) {
            "set_timer" -> {
                val s = Regex("\"seconds\":(\\d+)").find(args)?.groupValues?.get(1)?.toLong() ?: return result.trim()
                val ends = ENDS.find(result)?.groupValues?.get(1)?.trim()?.removeSuffix(".")
                "I've set a timer for ${length(s)}." + (ends?.let { " It ends at $it." } ?: "")
            }
            "set_alarm" -> {
                val h = Regex("\"hour\":(\\d+)").find(args)?.groupValues?.get(1)?.toInt() ?: return result.trim()
                val m = Regex("\"minute\":(\\d+)").find(args)?.groupValues?.get(1)?.toInt() ?: 0
                "I've set an alarm for %02d:%02d.".format(h, m)
            }
            // "Created "Drink water" (Daily at 09:00), id …": the name and the schedule, never the id or the note for the model.
            "scheduled_task_create" -> CREATED.find(result.trim())?.let { m ->
                "I've set up the reminder \"${m.groupValues[1]}\" (${m.groupValues[2]}). You can pause, change or delete it " +
                    "under Scheduled Tasks in the menu, or just ask me."
            } ?: "I've set up the reminder. You can pause, change or delete it under Scheduled Tasks in the menu, or just ask me."
            else -> result.trim()
        }
    }

    private val UNCONFIRMED = Regex("""\bunconfirmed\b""", RegexOption.IGNORE_CASE)
    private val ENDS = Regex("""\bends at ([^\n]+?)\.?\s*$""", RegexOption.IGNORE_CASE)

    private fun length(seconds: Long): String {
        val h = seconds / 3600
        val m = seconds % 3600 / 60
        val s = seconds % 60
        return listOfNotNull(
            h.takeIf { it > 0 }?.let { "$it hour" + if (it == 1L) "" else "s" },
            m.takeIf { it > 0 }?.let { "$it minute" + if (it == 1L) "" else "s" },
            s.takeIf { it > 0 }?.let { "$it second" + if (it == 1L) "" else "s" },
        ).joinToString(" ")
    }

    /** A paragraph the app adds to the user's message ("[Current time: …]"): not the user's words. */
    private val APP_NOTE = Regex("^\\[.*]$", RegexOption.DOT_MATCHES_ALL)

    private fun ownWords(request: String): String =
        request.split(Regex("\\n\\s*\\n")).map { it.trim() }.filterNot { it.isEmpty() || APP_NOTE.matches(it) }.joinToString("\n\n")
            .replace(Regex("\\[[^\\]\\n]*]"), " ")

    private val REPEATS = Regex("""\b(?:every|each|daily|weekdays?|weekends?|mondays|tuesdays|wednesdays|thursdays|fridays|saturdays|sundays|repeat\w*)\b""", RegexOption.IGNORE_CASE)

    private val NUMBER_WORDS = mapOf(
        "a" to 1, "an" to 1, "one" to 1, "two" to 2, "three" to 3, "four" to 4, "five" to 5, "six" to 6, "seven" to 7,
        "eight" to 8, "nine" to 9, "ten" to 10, "fifteen" to 15, "twenty" to 20, "thirty" to 30, "forty-five" to 45,
    )

    private val LENGTH = Regex(
        """\b(\d{1,4}|${NUMBER_WORDS.keys.sortedByDescending { it.length }.joinToString("|")})[\s-]*(hours?|hrs?|h|minutes?|mins?|m|seconds?|secs?|s)\b""",
        RegexOption.IGNORE_CASE,
    )
    private val HALF_HOUR = Regex("""\bhalf (?:an )?hour\b""", RegexOption.IGNORE_CASE)

    /** The timer length in seconds [words] give, or null: they must ask for a timer, with one length (units may add up). */
    internal fun timerSeconds(words: String): Long? {
        if (!Regex("""\btimer\b""", RegexOption.IGNORE_CASE).containsMatchIn(words) || REPEATS.containsMatchIn(words)) return null
        if (HALF_HOUR.containsMatchIn(words)) {
            val rest = words.replace(HALF_HOUR, " ")
            return if (LENGTH.containsMatchIn(rest) || Regex("""\d""").containsMatchIn(rest)) null else 1800
        }
        val parts = LENGTH.findAll(words).toList()
        if (parts.isEmpty()) return null
        // "1 hour 30 minutes" adds up; the same unit twice ("5 minutes or 10 minutes") is not one length.
        val units = parts.map { it.groupValues[2].lowercase().first() }
        if (units.distinct().size != units.size) return null
        // Any other number ("timer 2 for 5 minutes") makes it unclear which is meant.
        val rest = parts.fold(words) { acc, m -> acc.replace(m.value, " ") }
        if (Regex("""\d""").containsMatchIn(rest)) return null
        val total = parts.sumOf { m ->
            val n = m.groupValues[1].lowercase().let { NUMBER_WORDS[it]?.toLong() ?: it.toLong() }
            when (m.groupValues[2].lowercase().first()) { 'h' -> n * 3600; 'm' -> n * 60; else -> n }
        }
        return total.takeIf { it in 1..86_400 }
    }

    private val TIME = Regex("""\b(?:at|for|to)\s+(\d{1,2})(?:[:.](\d{2}))?\s*(a\.?m\.?|p\.?m\.?)?(?=\W|$)""", RegexOption.IGNORE_CASE)
    private val WAKE = Regex("""\bwake me\b""", RegexOption.IGNORE_CASE)

    /** The alarm time [words] give as (hour, minute), or null: an alarm or a wake-up, at one plain time. */
    internal fun alarmTime(words: String): Pair<Int, Int>? {
        val wake = WAKE.containsMatchIn(words)
        if (!wake && !Regex("""\balarm\b""", RegexOption.IGNORE_CASE).containsMatchIn(words)) return null
        if (REPEATS.containsMatchIn(words)) return null
        val times = TIME.findAll(words).toList()
        if (times.size != 1) return null
        val t = times.single()
        // No other number besides the time ("alarm 2 at 7:30").
        if (Regex("""\d""").containsMatchIn(words.replace(t.value, " "))) return null
        var hour = t.groupValues[1].toInt()
        val minute = t.groupValues[2].takeIf { it.isNotEmpty() }?.toInt() ?: 0
        val half = t.groupValues[3].lowercase().filter { it.isLetter() }
        if (minute > 59) return null
        when {
            half == "am" -> { if (hour !in 1..12) return null; if (hour == 12) hour = 0 }
            half == "pm" -> { if (hour !in 1..12) return null; if (hour != 12) hour += 12 }
            // "7:30" reads as the clock shows it; a bare hour ("at 6") only for a wake-up, in the morning.
            t.groupValues[2].isNotEmpty() -> if (hour > 23) return null
            wake -> if (hour !in 1..11) return null
            else -> return null
        }
        return hour to minute
    }

    fun note(tool: String): String =
        "Your reply says this is done or will be done, but $tool did not run in this turn, so it has not happened. Call $tool now with " +
            "the details from the request. Then tell the user in one plain sentence what the tool reported."
}
