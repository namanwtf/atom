package atom.core.agent

/**
 * An answer that shows data no tool gave: a small model asked "what was my last notification about?" wrote
 * "*Fetching notifications...*" and a list of "[App Name] - Title: "Notification Title"" without calling anything.
 * When a run called no tool and its answer has template placeholders or says it is fetching or has checked the
 * phone's data, ATOM sends it back once to call the tool that reads it. Plain chat ("Paris is the capital of France")
 * matches nothing and is left alone. Pure, so it is unit-tested.
 */
object MadeUpData {
    /**
     * Fill-in-the-blank fields for the phone's own data: "[App Name]", "[Sender]", "[Notification Title]", "[X]%".
     * Fields a draft has ("Dear [Name]", "[Your Name]", "[Date]") are left out: a written letter or invite is fine.
     */
    private val BRACKET = Regex(
        """\[(?:app|sender|caller|notification|battery|alarm|song|artist)""" +
            """(?: (?:names?|titles?|text|times?|levels?|percentage|details?|content|numbers?))?\](?!\()|\[(?:x{1,3}|n)\] ?%""",
        RegexOption.IGNORE_CASE,
    )

    /** Sample text a model writes in place of real notifications. */
    private val SAMPLE = Regex(
        """\b(?:notification title|this is (?:a|another) (?:sample |test )?notification)\b""",
        RegexOption.IGNORE_CASE,
    )

    /** Saying data is being fetched, in an answer that ends the turn: "Please wait while I gather", "*Fetching...*". */
    private val FETCHING = Regex(
        """\b(?:please wait while I|hold on while I|one moment while I|give me a moment while I)\b|""" +
            """(?:^|\*|\n)\s*(?:fetching|retrieving|checking|loading|gathering|looking up)\b[^\n.]{0,40}(?:\.\.\.|…)""",
        RegexOption.IGNORE_CASE,
    )

    /**
     * What the phone itself knows: what a claim to have read it is about. Plural "messages", "texts", "files": "I've
     * read your message" answers the user's own words, not their inbox.
     */
    private const val PHONE_DATA =
        "(?:your |the phone'?s? |the device'?s? )(?:recent |latest |last |current |new |unread |missed )?" +
            "(?:notifications?|messages|sms|texts|inbox|battery|charge|alarms?|timers?|calendar|events|meetings|" +
            "apps|app usage|screen time|calls|call log|contacts|clipboard|storage|location|files|photos|device|phone)"

    /** "I have checked your notifications", "I will now check your battery", "let me fetch your messages". */
    private val CLAIMS = Regex(
        """\b(?:I(?:'ve| have)? (?:just )?(?:checked|fetched|retrieved|looked (?:at|up|through)|scanned|gone through|pulled up)|""" +
            """(?:I will|I'll|I am going to|I'm going to|let me) (?:now |quickly |first )?""" +
            """(?:check|fetch|retrieve|look (?:at|up|through)|read|scan|go through|pull up|gather))\s+$PHONE_DATA\b""",
        RegexOption.IGNORE_CASE,
    )

    /** True when [answer], from a run that called no tool, shows or claims data that only a tool could have given. */
    fun suspect(answer: String): Boolean =
        BRACKET.containsMatchIn(answer) || SAMPLE.containsMatchIn(answer) || FETCHING.containsMatchIn(answer) ||
            CLAIMS.containsMatchIn(answer)

    /**
     * A tool that reads one kind of phone data, the words that ask for it, and the group that has it. [itself]: it
     * reads everything with no arguments and changes nothing, so ATOM may run it itself for the model.
     */
    private class Reader(val words: Regex, val tool: String, val group: String, val what: String, val itself: Boolean = false)

    private val READERS = listOf(
        Reader(Regex("notif|benachrichtigung|notificaci", RegexOption.IGNORE_CASE), "notifications_current", "messages", "notifications (notification_history for older ones)", itself = true),
        Reader(Regex("battery|charg|akku|bater", RegexOption.IGNORE_CASE), "device_status", "phone", "battery and device status", itself = true),
        Reader(Regex("alarm|timer|wecker|réveil", RegexOption.IGNORE_CASE), "alarms_and_timers", "clock", "alarms and timers", itself = true),
        Reader(Regex("recent apps?|apps? (?:i|did i)|app usage|screen time|used apps?", RegexOption.IGNORE_CASE), "app_usage", "personal", "recently used apps", itself = true),
        Reader(Regex("\\b(?:sms|texts?|messages?)\\b", RegexOption.IGNORE_CASE), "sms_search", "messages", "text messages"),
        Reader(Regex("\\bcall(?:s|ed| log)\\b|who called", RegexOption.IGNORE_CASE), "call_log_search", "messages", "calls"),
        Reader(Regex("calendar|meeting|event|appointment|agenda", RegexOption.IGNORE_CASE), "calendar_search", "calendar", "calendar events"),
        Reader(Regex("clipboard", RegexOption.IGNORE_CASE), "get_clipboard", "phone", "the clipboard"),
        Reader(Regex("where am i|location", RegexOption.IGNORE_CASE), "time_and_location", "personal", "the location"),
    )

    /**
     * The tool ATOM runs itself when the model made data up: the first reader that [request] asks for, reads
     * everything without arguments and is among [offered]. Null when there is none (the model is only told).
     */
    fun readFor(request: String?, offered: Set<String>): String? =
        READERS.firstOrNull { r -> r.itself && request != null && r.words.containsMatchIn(request) && r.tool in offered }?.tool

    private val LAST_NOTIFICATION = Regex(
        """\b(?:last|latest|newest|most recent)\b[^.?!\n]{0,30}\bnotification""", RegexOption.IGNORE_CASE,
    )
    private val ITEM = Regex("""^(just now|\d+ min ago|\d+ h ago|\d+ days ago) (.+)$""")

    /**
     * ATOM's own answer after it read the notifications itself for "what was my last notification?": the newest
     * line of [result], so the model, which made it up once, is not asked again. Null for any other request or tool,
     * or when there is no notification (the model then answers from the result).
     */
    fun answerFor(request: String?, tool: String, result: String): String? {
        if (tool != "notifications_current" || request == null || !LAST_NOTIFICATION.containsMatchIn(request)) return null
        // notifications_current lists the real ones first and the system's own, ongoing ones and ATOM's after a heading
        // ("System and ongoing notices:"): the heading is skipped, so only those left make the answer.
        val first = result.lineSequence().drop(1).map { it.trim() }
            .firstOrNull { it.isNotEmpty() && !(it.endsWith(":") && ITEM.matchEntire(it) == null) } ?: return null
        val m = ITEM.matchEntire(first) ?: return "Your last notification: $first"
        return "Your last notification (${m.groupValues[1]}): ${m.groupValues[2]}"
    }

    /** The note after ATOM ran [tool] itself: its result is in the conversation, just before this note. */
    fun readNote(tool: String): String =
        "You called no tool, so your reply was not from the phone, and it was not shown to the user. ATOM ran $tool " +
            "for you; its result is just above. Answer the request from that result only, in a sentence or two. Never " +
            "make data up."

    /**
     * The note that sends the model back. It names the tools that read what [request] asks about (all of them when
     * it names none), each with the enable_tools group to load first when it is not among [offered].
     */
    fun note(request: String?, offered: Set<String>): String {
        val asked = READERS.filter { r -> request != null && r.words.containsMatchIn(request) }.ifEmpty { READERS.take(4) }
        val tools = asked.joinToString("; ") { r ->
            if (r.tool in offered) "${r.tool} for ${r.what}"
            else "${r.tool} for ${r.what} (call enable_tools with groups \"${r.group}\" first)"
        }
        return "You called no tool, so you have no data from the phone yet, but your reply shows placeholder or " +
            "invented data or says it is fetching or has checked something. Never make data up. If the request needs " +
            "the phone's own data, call the tool that reads it now: $tools. Then answer from what it returns. If no " +
            "tool is needed, answer plainly without saying you checked anything."
    }
}
