package atom.core.agent

/**
 * An answer that only says what comes next ("I will tap Network & internet now.") and stops there: a small model
 * sometimes ends its turn with the plan for the next step instead of the tool call. ATOM sends it back once to take
 * that step or to answer. Only phone verbs count, and creating, setting up, saving or adding something ("I will now
 * create the scheduled task.", phone test e, run 51821533135, which then ended without the call), so "let me know"
 * or "I'll remind you at 9" are left alone. Pure, so it is unit-tested.
 */
object PendingStep {
    private val SAYS = Regex(
        """\b(?:I will|I'll|I am going to|I'm going to|we will|we'll|let me|let's|next,? I(?:'ll| will)?|now I(?:'ll| will)?|I need to|I should)\s+""" +
            """(?:now\s+|then\s+|next\s+|first\s+|go ahead and\s+)?""" +
            """(?:tap|click|press|open|type|enter|scroll|swipe|navigate|go to|go back|select|search|choose|turn|switch|toggle|find|read the screen|look at the screen|check the screen|""" +
            """create (?:the|a|an|this|that|it|your)|set (?:it|this|that|the|a|an) up|set up (?:the|a|an|this|that|your)|save (?:the|a|an|this|that|it|your)|add (?:the|a|an|this|that|it))\b""",
        RegexOption.IGNORE_CASE,
    )
    /** A sentence that narrates a step as under way: "Tapping on Network & internet in Settings." */
    private val DOING = Regex(
        """^(?:now\s+|next\s+|ok(?:ay)?,?\s+)?(?:tapping|clicking|pressing|opening|scrolling|swiping|navigating|going to|going back|selecting|searching|typing|entering|switching|turning)\b""",
        RegexOption.IGNORE_CASE,
    )
    private val SENTENCE_END = Regex("(?<=[.!?:])\\s+")

    /** A step left to the user: "Please tap the checklist button again", "You need to press Save". */
    private val ASKS = Regex(
        """\b(?:please|kindly|you(?:'ll| will)? (?:need|have|want) to|you (?:should|must) (?:now\s+)?(?:just\s+)?)\s*""" +
            """(?:now\s+|then\s+|manually\s+|just\s+|go ahead and\s+)?""" +
            """(?:tap|click|press|hit|select|type|enter|scroll|swipe|choose|toggle|open)\b""",
        RegexOption.IGNORE_CASE,
    )

    /** Steps only the user can or should take: their secrets, their money, their body, their consent. */
    private val USERS_OWN = Regex(
        """\b(?:password|passcode|pin|sign[ -]?in|log[ -]?in|fingerprint|face|captcha|verification|one-time|otp|code|pay|payment|purchase|buy|order|card|permission|allow|grant|unlock|delete|post|publish)\b""",
        RegexOption.IGNORE_CASE,
    )

    /**
     * Asking leave for what the user already asked: "Would you like me to proceed with creating the automation?",
     * "Shall I go ahead?", "If so, I will set it up now."
     */
    private val PROCEED = Regex(
        """\b(?:would you like me to|do you want me to|shall I|should I)\s+(?:now\s+)?""" +
            """(?:proceed|go ahead|continue|do (?:it|that|this)|set (?:it|this|that) up|create (?:it|this|that))\b|""" +
            """\bif (?:so|yes|you agree|you confirm),?\s+I(?:'ll| will)\s+(?:now\s+)?(?:proceed|go ahead|set (?:it|this|that) up|do (?:it|that|this)|create (?:it|this|that))\b""",
        RegexOption.IGNORE_CASE,
    )

    /**
     * True when one of the last two sentences of [answer] asks whether to go ahead with the request. Steps that need
     * the user (a payment, a deletion, a password...) are left alone: ATOM asks before those itself.
     */
    fun askedToProceed(answer: String): Boolean {
        val sentences = answer.trim().takeLast(MAX_TAIL).split(SENTENCE_END).filter { it.isNotBlank() }
        val tail = sentences.takeLast(2)
        return tail.any { PROCEED.containsMatchIn(it) } && tail.none { USERS_OWN.containsMatchIn(it) }
    }

    /** True when one of the last two sentences of [answer] announces a phone step still to be taken. */
    fun announced(answer: String): Boolean {
        val sentences = answer.trim().takeLast(MAX_TAIL).split(SENTENCE_END).filter { it.isNotBlank() }
        return sentences.takeLast(2).any { SAYS.containsMatchIn(it) || DOING.containsMatchIn(it.trim()) }
    }

    /**
     * True when one of the last two sentences of [answer] leaves a phone step to the user that ATOM could take itself.
     * Steps that need the user (a password, a payment, a permission prompt...) are left alone.
     */
    fun handedOff(answer: String): Boolean {
        val sentences = answer.trim().takeLast(MAX_TAIL).split(SENTENCE_END).filter { it.isNotBlank() }
        return sentences.takeLast(2).any { ASKS.containsMatchIn(it) && !USERS_OWN.containsMatchIn(it) }
    }

    const val HANDOFF_NOTE =
        "Your reply asks the user to do a step on the phone that you can do yourself. If the request is not done yet, " +
            "do that step now with a tool call (read_screen gives the ids), then carry on until it is done. Leave a step " +
            "to the user only when it needs them: a password, a payment or a permission prompt."

    const val PROCEED_NOTE =
        "The user already asked for this, so do not ask whether to go ahead: do it now with the tool call. ATOM asks " +
            "the user itself before anything risky. If something the request needs is missing (who, what or when), ask " +
            "only for that."

    const val NOTE =
        "Your reply says what you will do next, but you stopped without doing it. If the request is not done yet, take " +
            "that step now with a tool call. If the screen shows the request is done, answer in one sentence and do not " +
            "describe further steps."

    private const val MAX_TAIL = 400
}
