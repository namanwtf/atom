package atom.app.agent

import atom.app.data.StoredMessage
import atom.core.llm.ChatMessage
import atom.core.llm.ContentPart
import atom.core.llm.ToolCall
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** After a run the user stopped, the next message says so to the model, so it is not taken as "carry on". */
class AfterStopHistoryTest {
    private val call = ToolCall("call_stop_1", "device_status", "{}")

    private fun stoppedRun(next: String) = listOf(
        StoredMessage(ChatMessage.user("Check the device status, then write a long report.")),
        StoredMessage(ChatMessage.assistant("", listOf(call))),
        StoredMessage(ChatMessage.toolResult(call, listOf(ContentPart.Text(TaskRunner.STOPPED_RESULT)))),
        StoredMessage(ChatMessage.assistant("Stopped after 1 step, before ATOM gave an answer.\nNot finished: device_status")),
        StoredMessage.notice("Stopped"),
        StoredMessage(ChatMessage.user(next)),
    )

    @Test
    fun theMessageAfterAStopSaysTheLastRequestWasStopped() {
        val last = ModelHistory.build(stoppedRun("Reply with just the word OK.")).messages.last()
        assertTrue(last.text.startsWith(ModelHistory.AFTER_STOP))
        assertTrue(last.text.endsWith("Reply with just the word OK."))
    }

    @Test
    fun onlyTheFirstMessageAfterTheStopCarriesIt() {
        val more = stoppedRun("Reply with just the word OK.") + listOf(
            StoredMessage(ChatMessage.assistant("OK")),
            StoredMessage(ChatMessage.user("Thanks")),
        )
        val users = ModelHistory.build(more).messages.filter { it.role == atom.core.llm.Role.User }
        assertEquals(listOf(false, true, false), users.map { it.text.startsWith(ModelHistory.AFTER_STOP) })
    }

    @Test
    fun aFinishedRunAddsNothing() {
        val done = listOf(
            StoredMessage(ChatMessage.user("hi")),
            StoredMessage(ChatMessage.assistant("Hello!")),
            StoredMessage(ChatMessage.user("Reply with just the word OK.")),
        )
        assertEquals("Reply with just the word OK.", ModelHistory.build(done).messages.last().text)
    }

    @Test
    fun theStoppedSummaryIsRecognised() {
        assertTrue(RunSummary.isStopped("Stopped after 3 steps, before ATOM gave an answer.\nDone: x"))
        assertFalse(RunSummary.isStopped("Stopped after 3 steps because the last steps kept repeating."))
        assertFalse(RunSummary.isStopped("The run failed after 2 steps, before ATOM gave an answer."))
    }
}
