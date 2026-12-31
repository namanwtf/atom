package atom.app.agent

import atom.app.data.EntryKind
import atom.app.data.StoredMessage
import atom.app.ui.common.humanizeTool
import atom.core.llm.Role

/**
 * Every run ends with words for the user. When the model left none (it was stopped, the connection was lost, it hit a
 * limit, or it only thought and called tools), ATOM writes a short plain summary from the run's own steps: what was
 * done, what failed, the model's last note, and that the request isn't confirmed finished.
 */
internal object RunSummary {
    private const val STOPPED_END = ", before ATOM gave an answer."

    /** Whether [text] is the summary of a run the user stopped. */
    private const val NOT_CONFIRMED = "Not confirmed: whether your request was done. Send a message to continue, or ask what it found."

    /**
     * The summary as the model reads it: without the line that tells the user to send a message to continue, which a
     * small model took as an order to carry on with the stopped request when the next message came.
     */
    fun forModel(text: String): String = text.lineSequence().filterNot { it == "- $NOT_CONFIRMED" }.joinToString("\n").trimEnd()

    fun isStopped(text: String): Boolean = text.startsWith("Stopped after ") && text.lineSequence().first().endsWith(STOPPED_END)

    /**
     * Whether the chat shows an answer at the end of [stored]: the last visible assistant message after the latest
     * user message or notice has text and no tool calls. Text written between tool calls sits inside the steps
     * group ([Transcript]) and does not count, nor does a turn that ended with thinking only.
     */
    fun answerShown(stored: List<StoredMessage>): Boolean {
        for (s in stored.asReversed()) {
            if (s.isVisibleUser || s.kind == EntryKind.Notice) return false
            if (s.kind != EntryKind.Message || s.hidden || s.message.role != Role.Assistant) continue
            return s.message.toolCalls.isEmpty() && s.message.text.isNotBlank()
        }
        return false
    }

    /**
     * The summary for a run that began at stored index [runStart] and ended with [outcome], or null when there is
     * nothing to say beyond the run's own notice (no steps and no notes). Call it before calls left open are closed,
     * so a call that was still running counts as unfinished, not as failed.
     */
    fun build(stored: List<StoredMessage>, runStart: Int, outcome: RunOutcome?, stuck: Boolean = false): String? {
        val run = stored.drop(runStart.coerceIn(0, stored.size))
        val calls = run.filter { it.isVisibleAssistant() }.flatMap { it.message.toolCalls }
        val results = run.filter { it.kind == EntryKind.Message && !it.hidden && it.message.role == Role.Tool }
            .associateBy { it.message.toolCallId }
        val note = run.lastOrNull { it.isVisibleAssistant() && it.message.text.isNotBlank() }?.message?.text?.trim()
        if (calls.isEmpty() && note == null) return null

        val n = calls.size
        val steps = if (n == 1) "1 step" else "$n steps"
        val head = when (outcome) {
            RunOutcome.Cancelled -> "Stopped after $steps$STOPPED_END"
            RunOutcome.Failed -> "The run failed after $steps, before ATOM gave an answer."
            RunOutcome.StepLimit -> if (stuck) {
                "Stopped after $steps because the last steps kept repeating."
            } else {
                "Stopped at the step limit after $steps."
            }
            RunOutcome.OutputLimit -> "The model ran out of room after $steps, before it gave an answer."
            else -> "Finished after $steps, but the model gave no final answer."
        }
        val done = calls.filter { results[it.id]?.isError == false }.map { it.name }
        val failed = calls.filter { results[it.id]?.isError == true }
        val open = calls.filter { results[it.id] == null }.map { it.name }
        val lastError = failed.lastOrNull()?.let { results[it.id]?.message?.text }?.let(::firstLine)

        val lines = buildList {
            if (done.isNotEmpty()) add("Done: " + tally(done))
            if (failed.isNotEmpty()) add("Failed: " + tally(failed.map { it.name }) + (lastError?.let { " (last error: $it)" } ?: ""))
            if (open.isNotEmpty()) add("Not finished: " + tally(open))
            if (note != null) add("Last note from the model: " + clip(note.lineSequence().joinToString(" ").trim(), NOTE_CHARS))
            add(NOT_CONFIRMED)
        }
        return head + "\n\n" + lines.joinToString("\n") { "- $it" }
    }

    /** `Read screen ×12, Shell ×3`: the most used tools first, at most [MAX_TOOLS] names. */
    private fun tally(names: List<String>): String {
        val counts = names.groupingBy { it }.eachCount().entries.sortedByDescending { it.value }
        val shown = counts.take(MAX_TOOLS).joinToString(", ") { (name, count) -> humanizeTool(name) + if (count > 1) " ×$count" else "" }
        val rest = counts.size - MAX_TOOLS
        return if (rest > 0) "$shown and $rest more" else shown
    }

    private fun firstLine(text: String): String? =
        text.lineSequence().map { it.trim() }.firstOrNull { it.isNotEmpty() }?.let { clip(it, ERROR_CHARS) }

    private fun clip(text: String, max: Int): String = if (text.length <= max) text else text.take(max - 1).trimEnd() + "…"

    private fun StoredMessage.isVisibleAssistant() = kind == EntryKind.Message && !hidden && message.role == Role.Assistant

    private const val MAX_TOOLS = 5
    private const val ERROR_CHARS = 140
    private const val NOTE_CHARS = 280
}
