package atom.core.agent

/**
 * An answer that only says what comes next ("I will tap Network & internet now.") and stops there: a small model
 * sometimes ends its turn with the plan for the next step instead of the tool call. ATOM sends it back once to take
 * that step or to answer. Only phone verbs count, so "let me know" or "I'll remind you at 9" are left alone. Pure,
 * so it is unit-tested.
 */
object PendingStep {
    private val SAYS = Regex(
        """\b(?:I will|I'll|I am going to|I'm going to|we will|we'll|let me|let's|next,? I(?:'ll| will)?|now I(?:'ll| will)?|I need to|I should)\s+""" +
            """(?:now\s+|then\s+|next\s+|first\s+|go ahead and\s+)?""" +
            """(?:tap|click|press|open|type|enter|scroll|swipe|navigate|go to|go back|select|search|choose|turn|switch|toggle|find|read the screen|look at the screen|check the screen)\b""",
        RegexOption.IGNORE_CASE,
    )
    /** A sentence that narrates a step as under way: "Tapping on Network & internet in Settings." */
    private val DOING = Regex(
        """^(?:now\s+|next\s+|ok(?:ay)?,?\s+)?(?:tapping|clicking|pressing|opening|scrolling|swiping|navigating|going to|going back|selecting|searching|typing|entering|switching|turning)\b""",
        RegexOption.IGNORE_CASE,
    )
    private val SENTENCE_END = Regex("(?<=[.!?:])\\s+")

    /** True when one of the last two sentences of [answer] announces a phone step still to be taken. */
    fun announced(answer: String): Boolean {
        val sentences = answer.trim().takeLast(MAX_TAIL).split(SENTENCE_END).filter { it.isNotBlank() }
        return sentences.takeLast(2).any { SAYS.containsMatchIn(it) || DOING.containsMatchIn(it.trim()) }
    }

    const val NOTE =
        "Your reply says what you will do next, but you stopped without doing it. If the request is not done yet, take " +
            "that step now with a tool call. If the screen shows the request is done, answer in one sentence and do not " +
            "describe further steps."

    private const val MAX_TAIL = 400
}
