package atom.app.agent

/** Which kind of model a task should start on. */
enum class Tier { LIGHT, STRONG }

/** A routing verdict plus the one-line reason behind it (shown when the user asks why). */
data class RoutingDecision(val tier: Tier, val reason: String)

/**
 * Up-front, rule-based judge for Smart model routing. Pure and deterministic: no model calls, no I/O.
 *
 * The bias is deliberate. A task only goes to [Tier.LIGHT] when it positively looks like one short device action
 * and nothing in it hints at more. Everything else, including anything unclear, goes to [Tier.STRONG]: getting a big
 * task right the first time matters more than saving a little on a small one.
 *
 * Order of judgement:
 *  1. Heavy tool groups in play  -> STRONG.
 *  2. Any [strongRules] match     -> STRONG (money, messaging, destructive changes, coding, browser, terminal,
 *     research and long writing, multi-step or multi-item work, anything that reads as big).
 *  3. Short request that matches a [lightRules] one-step action -> LIGHT.
 *  4. Otherwise (unclear)         -> STRONG.
 *
 * To extend: add a [Rule] to the matching list. Patterns run against the lowercased, whitespace-collapsed prompt.
 */
object TaskClassifier {
    /** Tool groups (see ToolGroups) that mean the task is expected to go beyond a single device action. */
    val heavyToolGroups: Set<String> = setOf(
        "browser", "terminal", "linux", "sites", "background", "subagents", "messages",
        "automation", "skills", "memory", "files", "images", "calendar", "system",
    )

    /** Longest request, in words, that can still be treated as a single step. */
    const val MAX_LIGHT_WORDS = 12

    fun classify(prompt: String, enabledToolGroups: Set<String> = emptySet()): Tier =
        decide(prompt, enabledToolGroups).tier

    fun decide(prompt: String, enabledToolGroups: Set<String> = emptySet()): RoutingDecision {
        val text = normalize(prompt)
        if (text.isEmpty()) return RoutingDecision(Tier.STRONG, "empty request, playing safe")

        enabledToolGroups.firstOrNull { it.lowercase() in heavyToolGroups }?.let {
            return RoutingDecision(Tier.STRONG, "needs the $it tools")
        }
        strongRules.firstOrNull { it.matches(text) }?.let {
            return RoutingDecision(Tier.STRONG, it.reason)
        }
        val words = text.split(' ').size
        if (words > MAX_LIGHT_WORDS) {
            return RoutingDecision(Tier.STRONG, "long request, may be more than one step")
        }
        lightRules.firstOrNull { it.matches(text) }?.let {
            return RoutingDecision(Tier.LIGHT, it.reason)
        }
        return RoutingDecision(Tier.STRONG, "unclear how big this is, playing safe")
    }

    private class Rule(val reason: String, pattern: String, unless: String? = null) {
        private val re = Regex(pattern)
        private val guard = unless?.let(::Regex)
        fun matches(text: String) = re.containsMatchIn(text) && (guard == null || !guard.containsMatchIn(text))
    }

    private val FILLER = Regex("^(?:(?:hey|hi|ok|okay) )?(?:atom[, ]+)?(?:please |pls |kindly )?(?:(?:can|could|would|will) you (?:please )?|i want you to |i need you to |i'd like you to )?(?:please |pls )?")
    private val NOT_A_PERSON = "(?!(?:me|on|in|from|of|size|field|box|to|messages?|log|history|app|it|this|that)\\b)"

    private fun normalize(prompt: String): String {
        val flat = prompt.lowercase().replace('’', '\'').replace(Regex("\\s+"), " ").trim()
        return flat.replace(FILLER, "").trim().trimEnd('.', '!', '?', ' ')
    }

    /** Anything here makes the task STRONG. Checked before the light rules, so these always win. */
    private val strongRules = listOf(
        Rule(
            "involves money or payments",
            "\\b(?:pay|paying|payment|payments|bill|bills|invoice|transfer|buy|purchase|order|checkout|check out|bank|banking|" +
                "upi|paypal|venmo|gpay|paytm|phonepe|refund|subscribe|subscription|donate|invest|stocks?|crypto|bitcoin|wallet|" +
                "credit card|debit card|loan|emi|salary|taxes|tax|rent|price|prices|cost|costs|budget|money|cash|rupees?|dollars?|" +
                "usd|inr)\\b|[\$₹€£]\\s?\\d",
        ),
        Rule(
            "sends a message or email to someone",
            "\\b(?:send|forward|reply|respond|compose)\\b|" +
                "\\b(?:message|msg|text|dm|ping|call|email|e-mail|mail|tell|whatsapp|tweet)\\s+$NOT_A_PERSON\\w+|" +
                "\\b(?:on|via|through|over|using) (?:whatsapp|telegram|signal|sms|imessage|messenger|slack|discord|email|gmail)\\b",
        ),
        Rule(
            "deletes or changes data that may matter",
            "\\b(?:delete|deleting|erase|wipe|remove|uninstall|format|factory reset|overwrite|rename|move all|empty (?:the )?trash|" +
                "clear (?:all |my |the )?(?:data|cache|history|storage)|free up|clean up|clean|optimi[sz]e|" +
                "change my|update my|edit my|modify|reset|restore|backup|back up|migrate|sync)\\b",
            unless = "\\b(?:alarms?|timers?|clipboard|notifications?)\\b",
        ),
        Rule(
            "books, schedules or changes something real-world",
            "\\b(?:book|reserve|reservation|reschedule|appointment|flight|hotel|ticket|cab|ride|uber|schedule|cancel my)\\b",
        ),
        Rule(
            "coding or building software",
            "\\b(?:code|coding|coder|bug|bugs|debug|script|scripts|function|functions|compile|refactor|program|programming|repo|" +
                "repository|github|git|commit|pull request|python|javascript|typescript|kotlin|java|html|css|sql|json|api|regex|" +
                "algorithm|vibe|stack trace|exception|crash|crashes|deploy|database|server|backend|frontend|unit tests?|" +
                "develop|implement|software)\\b|" +
                "\\b(?:build|make|create|develop|code)\\s+(?:me\\s+)?(?:an?\\s+)?(?:\\w+\\s+)?(?:app|website|game|bot|site|extension|tool|plugin)\\b",
        ),
        Rule(
            "needs the Linux terminal",
            "\\b(?:terminal|linux|shell|bash|zsh|command line|command-line|cli|ssh|sudo|apt|apt-get|pip|npm|curl|wget|docker|chmod|grep|cron)\\b|" +
                "\\brun (?:a |the )?(?:command|script)\\b",
        ),
        Rule(
            "needs the browser or the web",
            "\\b(?:browser|website|websites|webpage|web page|web|online|internet|google|search|look up|lookup|browse|url|link|https?|www|" +
                "download|upload|sign in|log in|login|log into|form|news|weather)\\b|\\.(?:com|org|net|io|in|co)\\b",
        ),
        Rule(
            "research, analysis or long writing",
            "\\b(?:research|compare|comparison|versus|vs|analy[sz]e|analysis|summari[sz]e|summary|report|essay|article|blog|story|" +
                "poem|letter|speech|plan|planning|itinerary|proposal|presentation|slides?|table|spreadsheet|pros and cons|" +
                "recommend|recommendation|best|top \\d+|explain|write|rewrite|draft|translate|brainstorm|ideas|outline|list of|" +
                "review|evaluate|decide|choose|suggest|help me|teach|learn|study|quiz|resume|cv|cover letter)\\b",
        ),
        Rule(
            "troubleshooting that needs several steps",
            "\\b(?:fix|troubleshoot|diagnose|figure out|why (?:is|does|isn't|won't|can't)|not working|broken|issue|problem|error|slow)\\b",
        ),
        Rule(
            "several steps or several items",
            "\\b(?:then|after that|afterwards|next|first|finally|step by step|for each|and also|as well as|also)\\b|" +
                "\\b(?:\\d+|two|three|four|five|six|several|multiple|many|both)\\s+(?:apps?|files?|photos?|pictures?|screenshots?|" +
                "videos?|contacts?|emails?|messages?|sites?|websites?|pages?|items?|documents?|folders?|tabs?)\\b|,.*,|\\band\\b.*\\band\\b",
        ),
        Rule(
            "looks big or open-ended",
            "\\b(?:entire|whole|everything|comprehensive|detailed|thorough|in[- ]depth|from scratch|end[- ]to[- ]end|complex|" +
                "complicated|multi-?step|all (?:of )?(?:my|the)|every|each|automate|automatically|whenever|workflow|project|" +
                "organi[sz]e|sort out|manage|install|configure|set ?up)\\b",
            unless = "\\b(?:alarms?|timers?)\\b",
        ),
    )

    /** One-step device actions. Only consulted when no strong rule matched and the request is short. */
    private val lightRules = listOf(
        Rule("one-step alarm or timer", "\\b(?:alarms?|timers?|stopwatch)\\b|\\bwake me up\\b"),
        Rule(
            "one-step device setting",
            "\\b(?:do not disturb|dnd|brightness|volume|silent mode|vibrate|ringer|ring mode|sound mode|dark mode|light mode|" +
                "wi-?fi|bluetooth|flashlight|torch|airplane mode|hotspot|mute|unmute|screen timeout|auto-?rotate|" +
                "location services|nfc|battery saver)\\b",
        ),
        Rule("read the screen", "\\bwhat(?:'s| is) on (?:my |the )?screen\\b|\\bread (?:my |the )?screen\\b|\\bwhat am i looking at\\b"),
        Rule(
            "device status question",
            "\\b(?:storage|battery|free space|disk space|ram|charging|device status|phone status)\\b|\\bwhat(?:'s| is) the (?:time|date)\\b|\\bwhat time\\b",
        ),
        Rule("clipboard", "\\bclipboard\\b|\\bpaste\\b|\\bcopy that\\b"),
        Rule(
            "media control",
            "\\b(?:pause|play|resume|skip|stop)\\b.*\\b(?:music|song|video|track|media|podcast)\\b|\\b(?:next|previous) (?:song|track)\\b",
        ),
        Rule("open an app", "^(?:open|launch)\\s+(?!.*\\b(?:and|then|to|for|with|that)\\b)[a-z0-9 .&'-]{1,30}$"),
        Rule("small talk", "^(?:hi|hello|hey|thanks|thank you|ok|okay)(?: atom)?$"),
    )
}
