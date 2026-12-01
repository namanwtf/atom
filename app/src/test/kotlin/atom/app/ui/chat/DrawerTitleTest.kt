package atom.app.ui.chat

import atom.app.agent.LiveRun
import atom.app.agent.withMetaOf
import atom.app.data.Conversation
import atom.app.data.StoredMessage
import atom.app.data.TitleSource
import atom.core.llm.ChatMessage
import atom.ui.feature.RunPhase
import atom.ui.feature.RunSource
import kotlin.test.Test
import kotlin.test.assertEquals

/** A rename after a run shows at once in the conversation list and the delete dialog (#65). */
class DrawerTitleTest {
    private fun run(title: String, phase: RunPhase) = LiveRun(
        runId = "r", conversation = Conversation.empty("c", 0).copy(title = title), source = RunSource.Chat,
        phase = phase, turnStart = 0, startedAt = 0,
    )

    @Test
    fun afterTheRunTheSavedNameWins() {
        assertEquals("Fruit test", drawerTitle("Fruit test", run("Reply with just the word PINEAPPLE.", RunPhase.Done)))
        assertEquals("Fruit test", drawerTitle("Fruit test", run("Reply with just the word PINEAPPLE.", RunPhase.Failed)))
    }

    @Test
    fun whileRunningTheLiveRecordWins() {
        // A new chat is not saved yet; a title generated mid-run lands in the live record first.
        assertEquals("Weather today", drawerTitle("", run("Weather today", RunPhase.Running)))
        assertEquals("Generated", drawerTitle("Placeholder", run("Generated", RunPhase.Running)))
        assertEquals("Saved", drawerTitle("Saved", run("", RunPhase.Running)))
    }

    @Test
    fun withoutARunOrASavedNameNothingIsLost() {
        assertEquals("Saved", drawerTitle("Saved", null))
        assertEquals("Live", drawerTitle("", run("Live", RunPhase.Done)))
    }

    @Test
    fun aFinishedRunTakesTheSavedSettingsButKeepsItsMessages() {
        val live = Conversation.empty("c", 0).copy(title = "Old", messages = listOf(StoredMessage(ChatMessage.user("hi"))))
        val saved = Conversation.empty("c", 0).copy(title = "Fruit test", titleSource = TitleSource.User, pinned = true, reasoningEnabled = true)
        val merged = live.withMetaOf(saved)
        assertEquals("Fruit test", merged.title)
        assertEquals(TitleSource.User, merged.titleSource)
        assertEquals(true, merged.pinned)
        assertEquals(true, merged.reasoningEnabled)
        assertEquals(live.messages, merged.messages)
    }
}
