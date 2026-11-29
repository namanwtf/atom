package atom.app.agent

import atom.app.data.StoredMessage
import atom.core.llm.ChatMessage
import atom.core.llm.ContentPart
import atom.core.llm.ToolCall
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Every finished, stopped or failed run ends with words for the user. On a real phone runs of 12, 65 and 36 steps
 * ended with only "Completed N steps" and no sentence at all.
 */
class RunSummaryTest {
    private fun user(text: String, steering: Boolean = false) = StoredMessage(ChatMessage.user(text), steering = steering)

    private fun answer(text: String, reasoning: String? = null) = StoredMessage(ChatMessage.assistant(text), reasoning = reasoning)

    private fun calls(text: String, vararg calls: ToolCall) = StoredMessage(ChatMessage.assistant(text, calls.toList()))

    private fun result(call: ToolCall, text: String, error: Boolean = false) =
        StoredMessage(ChatMessage.toolResult(call, listOf(ContentPart.Text(text))), isError = error)

    private val read1 = ToolCall("r1", "read_screen", "{}")
    private val read2 = ToolCall("r2", "read_screen", "{}")
    private val shell = ToolCall("s1", "shell", """{"command":"pm list packages"}""")
    private val tap = ToolCall("t1", "tap", """{"x":1,"y":2}""")

    @Test
    fun aFinalAnswerCountsAsShown() {
        val stored = listOf(user("hi"), calls("", read1), result(read1, "screen"), answer("It's done."))
        assertTrue(RunSummary.answerShown(stored))
    }

    @Test
    fun textBetweenToolCallsSitsInTheStepsAndIsNoAnswer() {
        // The old check counted this as answered, so the run got neither an answer nor a notice.
        val stored = listOf(user("hi"), calls("Let me look at the launcher.", read1), result(read1, "screen"))
        assertFalse(RunSummary.answerShown(stored))
    }

    @Test
    fun aLastTurnWithOnlyThinkingIsNoAnswer() {
        val stored = listOf(user("?"), calls("", read1), result(read1, "screen"), answer("", reasoning = "maybe it can't be done"))
        assertFalse(RunSummary.answerShown(stored))
    }

    @Test
    fun anAnswerBeforeAMessageSentToTheRunningTaskIsNotTheRunsAnswer() {
        val stored = listOf(user("do it"), answer("Working on it."), user("and be careful", steering = true), calls("", read1), result(read1, "x"))
        assertFalse(RunSummary.answerShown(stored))
    }

    @Test
    fun aStoppedRunGetsASummaryOfItsSteps() {
        val stored = listOf(
            user("modify the honor launcher"),
            calls("Checking which launcher is installed.", read1),
            result(read1, "Home screen"),
            calls("", shell),
            result(shell, "Permission denial: requires android.permission.WRITE_SECURE_SETTINGS\nmore", error = true),
            calls("", read2, tap),
            result(read2, "Home screen"),
        )
        val text = assertNotNull(RunSummary.build(stored, 0, RunOutcome.Cancelled))
        assertTrue(text.startsWith("Stopped after 4 steps, before ATOM gave an answer."), text)
        assertTrue("- Done: Read screen ×2" in text, text)
        assertTrue("- Failed: Shell (last error: Permission denial: requires android.permission.WRITE_SECURE_SETTINGS)" in text, text)
        assertTrue("- Not finished: Tap" in text, text)
        assertTrue("- Last note from the model: Checking which launcher is installed." in text, text)
        assertTrue("Not confirmed" in text, text)
    }

    @Test
    fun theHeadSaysHowTheRunEnded() {
        val stored = listOf(user("go"), calls("", read1), result(read1, "x"))
        fun head(outcome: RunOutcome?, stuck: Boolean = false) = RunSummary.build(stored, 0, outcome, stuck)!!.lineSequence().first()
        assertEquals("The run failed after 1 step, before ATOM gave an answer.", head(RunOutcome.Failed))
        assertEquals("Stopped at the step limit after 1 step.", head(RunOutcome.StepLimit))
        assertEquals("Stopped after 1 step because the last steps kept repeating.", head(RunOutcome.StepLimit, stuck = true))
        assertEquals("The model ran out of room after 1 step, before it gave an answer.", head(RunOutcome.OutputLimit))
        assertEquals("Finished after 1 step, but the model gave no final answer.", head(RunOutcome.Completed))
    }

    @Test
    fun onlyThisRunsStepsCount() {
        val earlier = listOf(user("old"), calls("", tap), result(tap, "ok"), answer("Old answer."))
        val stored = earlier + listOf(user("new"), calls("", read1), result(read1, "x"))
        val text = RunSummary.build(stored, earlier.size, RunOutcome.Cancelled)!!
        assertTrue(text.startsWith("Stopped after 1 step"), text)
        assertFalse("Tap" in text, text)
    }

    @Test
    fun aRunSteeredMidwayCountsAllItsSteps() {
        val stored = listOf(
            user("do it"),
            calls("", read1),
            result(read1, "x"),
            user("and be careful", steering = true),
            calls("", read2),
            result(read2, "y"),
        )
        assertTrue(RunSummary.build(stored, 0, RunOutcome.Failed)!!.startsWith("The run failed after 2 steps"))
    }

    @Test
    fun nothingToSayWithoutStepsOrNotes() {
        assertNull(RunSummary.build(listOf(user("hi")), 0, RunOutcome.Failed))
        assertNull(RunSummary.build(listOf(user("hi"), answer("", reasoning = "hmm")), 0, RunOutcome.Cancelled))
    }

    @Test
    fun manyToolsAreCappedAndCountedMostUsedFirst() {
        val names = listOf("a_one", "b_two", "c_three", "d_four", "e_five", "f_six")
        val stored = buildList {
            add(user("go"))
            names.forEachIndexed { i, n ->
                val c = ToolCall("x$i", n, "{}")
                add(calls("", c))
                add(result(c, "ok"))
            }
            repeat(3) { k ->
                val c = ToolCall("y$k", "f_six", "{}")
                add(calls("", c))
                add(result(c, "ok"))
            }
        }
        val done = RunSummary.build(stored, 0, RunOutcome.Cancelled)!!.lineSequence().first { it.startsWith("- Done:") }
        assertTrue(done.startsWith("- Done: F six ×4, "), done)
        assertTrue(done.endsWith(" and 1 more"), done)
    }
}
