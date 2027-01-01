package atom.app.agent

import atom.app.data.StoredMessage
import atom.core.llm.ChatMessage
import atom.core.llm.ContentPart
import atom.core.llm.Role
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
        assertTrue(last.text.startsWith("Reply with just the word OK."))
        assertTrue(last.text.endsWith(ModelHistory.AFTER_STOP))
    }

    @Test
    fun onlyTheFirstMessageAfterTheStopCarriesIt() {
        val more = stoppedRun("Reply with just the word OK.") + listOf(
            StoredMessage(ChatMessage.assistant("OK")),
            StoredMessage(ChatMessage.user("Thanks")),
        )
        val users = ModelHistory.build(more).messages.filter { it.role == Role.User }
        assertEquals(listOf(false, true, false), users.map { it.text.endsWith(ModelHistory.AFTER_STOP) })
    }

    @Test
    fun theStoppedRunShowsOnlyItsRequestAndSummary() {
        val sent = ModelHistory.build(stoppedRun("Reply with just the word OK.")).messages
        assertEquals(listOf(Role.User, Role.Assistant, Role.User), sent.map { it.role })
        assertTrue(sent.none { it.toolCalls.isNotEmpty() || it.role == Role.Tool })
        assertTrue(sent[1].text.startsWith("Stopped after 1 step"))
        assertTrue(sent[1].text.contains("Not finished: device_status"))
    }

    @Test
    fun theStoppedRequestIsMarkedOverAndTheNextOneIsNot() {
        val more = stoppedRun("Reply with just the word OK.") + listOf(
            StoredMessage(ChatMessage.assistant("OK")),
            StoredMessage(ChatMessage.user("Thanks")),
        )
        val users = ModelHistory.build(more).messages.filter { it.role == Role.User }
        assertEquals(listOf(true, false, false), users.map { it.text.startsWith(ModelHistory.STOPPED_REQUEST) })
        assertTrue(users[0].text.endsWith("Check the device status, then write a long report."))
    }

    @Test
    fun theModelIsNotToldToSendAMessageToContinue() {
        val summary = RunSummary.build(
            listOf(
                StoredMessage(ChatMessage.user("Check the device status.")),
                StoredMessage(ChatMessage.assistant("", listOf(call))),
            ),
            0,
            RunOutcome.Cancelled,
        )!!
        assertTrue(summary.contains("Send a message to continue"))
        val sent = ModelHistory.build(
            listOf(
                StoredMessage(ChatMessage.user("Check the device status.")),
                StoredMessage(ChatMessage.assistant("", listOf(call))),
                StoredMessage(ChatMessage.toolResult(call, listOf(ContentPart.Text(TaskRunner.STOPPED_RESULT)))),
                StoredMessage(ChatMessage.assistant(summary)),
                StoredMessage(ChatMessage.user("Reply with just the word OK.")),
            ),
        ).messages
        assertFalse(sent.any { it.text.contains("Send a message to continue") })
        assertTrue(sent.last().text.endsWith(ModelHistory.AFTER_STOP))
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
