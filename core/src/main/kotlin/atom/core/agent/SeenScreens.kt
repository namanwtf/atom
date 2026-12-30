package atom.core.agent

import atom.core.llm.ToolCall
import atom.core.tool.ToolResult

/**
 * A run that keeps looking at screens it has already seen. In the real-app benchmark (run 52745078445) ATOM deleted a
 * note in 90 s, then spent six more minutes and 1.4 million input tokens going round the same few Notes screens
 * (reopen the app, read it, press back, open the note list, cancel) because the app always opens with the keyboard
 * up and the model did not trust what it saw. [LoopGuard] never fired: each screenshot differs a little, so no
 * step repeated an earlier one exactly.
 *
 * This compares what the screen reads show instead: the app and its outline, without element ids, positions, the
 * keyboard state, the screenshot or the text read from its picture. Other numbers stay: a counter or a value that
 * changed is a new screen (a clock that shows seconds makes every read new, so the guard just never fires there). A
 * step that read a screen the run had not seen before is progress; a step whose screen reads were all screens seen
 * before is not. [nudgeAt] such steps in a row get one nudge: finish with what was seen. [stopAt] in a row end the
 * run like a stuck one, with the model's wrap-up. Steps without a screen read, and waiting steps, do not count either
 * way. Reads of ATOM's own screen ([ownPackage]) do not count: its status line changes with every step. Pure, so it
 * is unit-tested.
 */
internal class SeenScreens(
    private val ownPackage: String? = null,
    private val nudgeAt: Int = NUDGE_AT,
    private val stopAt: Int = STOP_AT,
) {
    private val seen = HashSet<String>()
    private var quiet = 0
    private var nudged = false

    fun after(calls: List<ToolCall>, results: List<ToolResult>): LoopGuard.Verdict {
        if (calls.isNotEmpty() && calls.all { RepeatedCalls.waits(it) }) return LoopGuard.Verdict()
        var read = false
        var fresh = false
        calls.forEachIndexed { i, c ->
            if (c.name != READ) return@forEachIndexed
            val r = results.getOrNull(i)?.takeIf { !it.isError } ?: return@forEachIndexed
            val sig = signature(r.text) ?: return@forEachIndexed
            if (ownPackage != null && sig.startsWith("$ownPackage\n")) return@forEachIndexed
            read = true
            if (seen.add(sig)) fresh = true
        }
        if (!read) return LoopGuard.Verdict()
        if (fresh) {
            quiet = 0
            nudged = false
            return LoopGuard.Verdict()
        }
        quiet++
        if (quiet >= stopAt) return LoopGuard.Verdict(stuck = true)
        if (quiet >= nudgeAt && !nudged) {
            nudged = true
            return LoopGuard.Verdict(nudge = NUDGE.replace("{n}", quiet.toString()))
        }
        return LoopGuard.Verdict()
    }

    companion object {
        const val NUDGE_AT = 5
        const val STOP_AT = 12
        private const val READ = "read_screen"

        const val NUDGE = "Your last {n} screen reads showed only screens you had already seen. Looking again will not " +
            "show anything new. If what you saw already shows the task is done (for example the item is gone from " +
            "the list, or the new value is shown), finish now and say what showed it. If it is not done, take one " +
            "clearly different step, or tell the user what is missing."

        private val APP = Regex("""^app:\s*(\S+)""")
        private val ELEMENT = Regex("""^\s*n\d+\b""")
        /** The element id at the start of a line, and positions such as (657,211). */
        private val ID = Regex("""^n\d+\b""")
        private val POSITION = Regex("""\(\d+,\d+\)""")

        /**
         * What a read_screen result shows, for comparing two reads: the app, then its element lines without ids and
         * positions. Null when [text] is not a screen read (an error, or a read of no app).
         */
        fun signature(text: String): String? {
            val lines = text.lineSequence().toList()
            val app = lines.firstOrNull()?.let { APP.find(it)?.groupValues?.get(1) } ?: return null
            val elements = lines.drop(1).filter { ELEMENT.containsMatchIn(it) }.map { POSITION.replace(ID.replace(it.trim(), ""), "").trim() }
            return app + "\n" + elements.joinToString("\n")
        }
    }
}
