package atom.core.agent

/**
 * Spots an answer that has started writing the same lines over and over while it streams: the phone test model,
 * answering greedily, wrote "*09:00 - WhatsApp: "Priya" - "I'm on my way"*" and a Telegram twin of it until the run
 * timed out eight minutes later. Once one line of at least [MIN_LINE] characters has come [TIMES] times, the turn is
 * stopped and keeps the text up to the second time that line began, so the checks that follow (made-up data, a step
 * only announced) can still send the model back. Lines in code fences and table rows are not counted. Pure, so it is
 * unit-tested; fed whole texts, so the cost per chunk stays small.
 */
class RepeatedLines {
    private val seen = HashMap<String, Int>()
    private val firstRepeat = HashMap<String, Int>()
    private var judged = 0
    private var inFence = false

    /** Where the kept text ends, once the answer is looping; null until then. */
    var cutAt: Int? = null
        private set

    /** Judges the complete lines of [text] (the whole answer so far) not judged yet; true once it is looping. */
    fun feed(text: CharSequence): Boolean {
        if (cutAt != null) return true
        while (true) {
            val end = text.indexOf('\n', judged)
            if (end < 0) return false
            val start = judged
            judged = end + 1
            val line = text.substring(start, end).trim()
            if (line.startsWith("```")) {
                inFence = !inFence
                continue
            }
            if (inFence || line.length < MIN_LINE || line.startsWith("|")) continue
            val n = (seen[line] ?: 0) + 1
            seen[line] = n
            if (n == 2) firstRepeat[line] = start
            if (n >= TIMES) {
                cutAt = firstRepeat[line] ?: start
                return true
            }
        }
    }

    companion object {
        /** A line this short ("---", "Yes.", a bullet) may well repeat in a real answer. */
        const val MIN_LINE = 12

        /** Times one line may come before the answer counts as looping: a refrain sung three times is fine. */
        const val TIMES = 5
    }
}
