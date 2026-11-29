package atom.app.ui.chat

import atom.app.agent.ChatItem
import atom.app.agent.RunOutcome
import atom.app.agent.Transcript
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

/** How the end of a run shows in the chat: an answer under the steps, and no "finished" look on a run that went on. */
class RunEndTranscriptTest {
    private val read1 = ToolCall("r1", "read_screen", "{}")
    private val read2 = ToolCall("r2", "read_screen", "{}")

    private fun result(call: ToolCall) = StoredMessage(ChatMessage.toolResult(call, listOf(ContentPart.Text("screen"))))

    @Test
    fun thePartBeforeAMessageSentToTheRunningTaskHasNoActionsWithoutAnAnswer() {
        val stored = listOf(
            StoredMessage(ChatMessage.user("modify the launcher")),
            StoredMessage(ChatMessage.assistant("", listOf(read1))),
            result(read1),
            StoredMessage(ChatMessage.user("and don't break anything"), steering = true),
            StoredMessage(ChatMessage.assistant("", listOf(read2))),
            result(read2),
            StoredMessage(ChatMessage.assistant("It can't be done: the launcher is a system app.")),
        )
        val turns = Transcript.of(stored).filterIsInstance<ChatItem.Turn>()
        assertEquals(2, turns.size)
        // The run went on after the first part: no retry and delete under it, as if it had ended without a reply.
        assertNull(turns[0].answer)
        assertFalse(turns[0].finished)
        assertTrue(turns[1].finished)
        assertEquals("It can't be done: the launcher is a system app.", turns[1].answer)
    }

    @Test
    fun aPartWithAnAnswerKeepsItsActions() {
        val stored = listOf(
            StoredMessage(ChatMessage.user("do it")),
            StoredMessage(ChatMessage.assistant("Started.")),
            StoredMessage(ChatMessage.user("faster"), steering = true),
            StoredMessage(ChatMessage.assistant("Done.")),
        )
        val turns = Transcript.of(stored).filterIsInstance<ChatItem.Turn>()
        assertTrue(turns.all { it.finished })
    }

    @Test
    fun theRunSummaryShowsAsTheAnswerBeforeTheStoppedNotice() {
        val stored = mutableListOf(
            StoredMessage(ChatMessage.user("?")),
            StoredMessage(ChatMessage.assistant("", listOf(read1))),
            result(read1),
            StoredMessage(ChatMessage.assistant(""), reasoning = "thinking when stopped"),
        )
        val summary = assertNotNull(atom.app.agent.RunSummary.build(stored, 0, RunOutcome.Cancelled))
        stored += StoredMessage(ChatMessage.assistant(summary))
        stored += StoredMessage.notice("Stopped")
        val items = Transcript.of(stored)
        val turn = items.filterIsInstance<ChatItem.Turn>().single()
        assertEquals(summary, turn.answer)
        assertTrue(turn.finished)
        assertTrue(items.last() is ChatItem.Notice)
    }
}
