package atom.app.agent

/** Which kind of model a task should start on. */
enum class Tier { LIGHT, STRONG }

/** A routing verdict plus the one-line reason behind it (shown when the user asks why). */
data class RoutingDecision(val tier: Tier, val reason: String)

/**
 * Up-front, rule-based judge for Smart model routing. Pure and deterministic: no model calls, no I/O.
 *
 * STRONG needs a positive reason; a short request with no sign of a big task is LIGHT. The cost of a wrong LIGHT is
 * bounded (the task can still be escalated later), so only clear signals of real work send a task to STRONG.
 *
 * Order of judgement:
 *  1. Heavy tool groups in play  -> STRONG.
 *  2. Any [strongRules] match     -> STRONG (money, messaging people, destructive or bulk changes, booking, coding,
 *     browsing, terminal, research and long writing, multi-step or multi-item work, explicitly big requests).
 *  3. A long request (over [MAX_LIGHT_WORDS] words) -> STRONG.
 *  4. Otherwise                   -> LIGHT.
 *
 * To extend: add a [Rule] to [strongRules]. Patterns run against the lowercased, whitespace-collapsed prompt.
 * [lightRules] only supply a friendlier reason for the common one-step actions; they never change the tier.
 */
object TaskClassifier {
    /** Tool groups (see ToolGroups) that mean the task is expected to go beyond a single device action. */
    val heavyToolGroups: Set<String> = setOf(
        "browser", "terminal", "linux", "sites", "background", "subagents", "automation", "skills",
    )

    /** Longest request, in words, that can still be treated as simple. */
    const val MAX_LIGHT_WORDS = 14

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
        if (text.split(' ').size > MAX_LIGHT_WORDS) {
            return RoutingDecision(Tier.STRONG, "long request, may be more than one step")
        }
        val reason = lightRules.firstOrNull { it.matches(text) }?.reason ?: SHORT_AND_SIMPLE
        return RoutingDecision(Tier.LIGHT, reason)
    }

    /**
     * [decide] for a turn in an ongoing conversation. [earlier] holds the conversation's earlier user requests,
     * newest first. A bare follow-up ("Continue where you left off", "yes", "do it") carries no signal of its own, so
     * it keeps the tier of the request it follows; anything with a signal of its own is judged on its own.
     */
    fun decideFollowUp(prompt: String, earlier: List<String>): RoutingDecision {
        val own = decide(prompt)
        if (own.tier == Tier.STRONG || !isBareFollowUp(prompt, own)) return own
        val task = earlier.firstOrNull { it.isNotBlank() && !isBareFollowUp(it, decide(it)) } ?: return own
        val previous = decide(task)
        return if (previous.tier == Tier.STRONG) RoutingDecision(Tier.STRONG, "continues a bigger task: ${previous.reason}") else own
    }

    /** True for a reply that only steers the task already under way. */
    private fun isBareFollowUp(prompt: String, decision: RoutingDecision): Boolean {
        val text = normalize(prompt)
        if (CONTINUATION.containsMatchIn(text)) return true
        return decision.tier == Tier.LIGHT && decision.reason == SHORT_AND_SIMPLE && text.split(' ').size <= MAX_FOLLOW_UP_WORDS
    }

    private const val SHORT_AND_SIMPLE = "short and simple"

    /** Longest reply, in words, that is read as steering the previous task rather than a new one. */
    private const val MAX_FOLLOW_UP_WORDS = 4

    private val CONTINUATION = Regex(
        """^(?:continue|go on|keep going|carry on|resume|proceed|go ahead|do it|yes|yeah|yep|yup|sure|ok|okay|retry|try again|keep at it|finish it|finish up)\b""",
    )

    private class Rule(val reason: String, pattern: String, unless: String? = null) {
        private val re = Regex(pattern)
        private val guard = unless?.let(::Regex)
        fun matches(text: String) = re.containsMatchIn(text) && (guard == null || !guard.containsMatchIn(text))
    }

    private val FILLER = Regex("""^(?:(?:hey|hi|ok|okay) )?(?:atom[, ]+)?(?:please |pls |kindly )?(?:(?:can|could|would|will) you (?:please )?|i want you to |i need you to |i'd like you to )?(?:please |pls )?""")

    private fun normalize(prompt: String): String {
        val flat = prompt.lowercase().replace('\u2019', '\'').replace(Regex("\\s+"), " ").trim()
        return flat.replace(FILLER, "").trim().trimEnd('.', '!', '?', ' ')
    }

    /** Any match makes the task STRONG. */
    private val strongRules = listOf(
        Rule(
            "involves money or payments",
            """\b(?:pay|paying|payment|payments|bill|bills|invoice|transfer|buy|purchase|order|checkout|check out|bank|banking|upi|paypal|venmo|gpay|paytm|phonepe|refund|subscribe|subscription|donate|invest|crypto|wallet|credit card|debit card|loan|emi|salary|taxes|tax|money)\b""",
        ),
        Rule(
            "sends a message or email to someone",
            """\b(?:send|forward|reply|respond|compose)\b|\b(?:message|msg|text|dm|email|e-mail|mail|tell|tweet)\s+(?!(?:me|on|in|from|of|size|field|box|to|messages?|log|history|app|it|this|that|now|today|yet|again|please|inbox|address|settings|notifications?|alerts?)\b)\w+|\b(?:on|via|through|over|using) (?:whatsapp|telegram|signal|sms|imessage|messenger|slack|discord|email|gmail)\b""",
        ),
        Rule(
            "deletes, cleans or bulk-changes data",
            """\b(?:delete|deleting|erase|wipe|remove|uninstall|format|factory reset|overwrite|rename|empty (?:the )?trash|clear (?:all |my |the )?(?:data|cache|history|storage)|free up|clean up|clean|optimi[sz]e|change my (?:password|pin|email|number|account)|reset|restore|backup|back up|migrate)\b""",
            unless = """\b(?:alarms?|timers?|clipboard|notifications?)\b""",
        ),
        Rule(
            "books or changes something real-world",
            """\b(?:book|reserve|reservation|reschedule|appointment|flight|hotel|ticket|cab|ride|uber|schedule|cancel my)\b""",
            unless = """\b(?:alarms?|timers?)\b""",
        ),
        Rule(
            "coding or building software",
            """\b(?:code|coding|coder|bug|bugs|debug|script|scripts|compile|refactor|programming|repo|repository|github|pull request|python|javascript|typescript|kotlin|html|css|sql|regex|algorithm|vibe|stack trace|deploy|unit tests?|backend|frontend|api)\b|\b(?:build|make|create|develop|code)\s+(?:me\s+)?(?:an?\s+)?(?:\w+\s+)?(?:app|website|game|bot|site|extension|tool|plugin)\b""",
        ),
        Rule(
            "needs the Linux terminal",
            """\b(?:terminal|linux|shell|bash|zsh|command line|command-line|ssh|sudo|apt-get|npm|curl|wget|docker|chmod)\b|\brun (?:a |the )?(?:command|script)\b""",
        ),
        Rule(
            "needs the browser",
            """\b(?:browse|browsing|download|upload|sign in|log in|login|log into|https?|www)\b|\bin (?:the )?browser\b|\.(?:com|org|net|io|co)\b""",
        ),
        Rule(
            "research, analysis or long writing",
            """\b(?:research|compare|comparison|versus|analy[sz]e|analysis|summari[sz]e|report|essay|blog|proposal|presentation|slides?|table|spreadsheet|pros and cons|write|rewrite|draft|brainstorm|outline|cover letter|resume|cv|itinerary)\b|\bplan(?:ning)?\b.*\b(?:trip|vacation|holiday|event|wedding|party)\b|\b(?:top|best) \d+|\blist of \d+|\bmake a list\b""",
        ),
        Rule(
            "troubleshooting that needs several steps",
            """\b(?:troubleshoot|diagnose|figure out why|find out why|root cause|investigate|keeps (?:crashing|freezing|restarting))\b""",
        ),
        Rule(
            "several steps or several items",
            """\b(?:then|after that|afterwards|finally|step by step|for each|and also|as well as)\b|\b(?:\d+|two|three|four|five|six|several|multiple|many|both)\s+(?:apps?|files?|photos?|pictures?|screenshots?|videos?|contacts?|emails?|messages?|sites?|websites?|pages?|items?|documents?|folders?|tabs?)\b|,.*,|,.*\band\b|\band\b.*\band\b""",
        ),
        Rule(
            "looks big or open-ended",
            """\b(?:entire|whole|everything|comprehensive|detailed|thorough|in[- ]depth|from scratch|end[- ]to[- ]end|complex|complicated|multi-?step|every (?:day|week|month|morning|evening|night)|automate|automatically|whenever|workflow|project|organi[sz]e|sort out|manage|configure|set ?up)\b""",
            unless = """\b(?:alarms?|timers?)\b""",
        ),
    )

    /** One-step actions, only used to give a clearer reason. */
    private val lightRules = listOf(
        Rule("one-step alarm or timer", """\b(?:alarms?|timers?|stopwatch)\b|\bwake me up\b"""),
        Rule(
            "one-step device setting",
            """\b(?:do not disturb|dnd|brightness|volume|silent mode|silence|vibrate|ringer|sound mode|dark mode|wi-?fi|bluetooth|flashlight|torch|airplane mode|hotspot|mute|unmute|screenshot)\b""",
        ),
        Rule("read the screen", """\bwhat(?:'s| is) on (?:my |the )?screen\b|\bread (?:my |the )?screen\b"""),
        Rule("device status question", """\b(?:storage|battery|free space|ram|charging)\b|\bwhat time\b"""),
        Rule("places a call", """^call\b"""),
        Rule("open an app", """^(?:open|launch)\b"""),
    )
}
