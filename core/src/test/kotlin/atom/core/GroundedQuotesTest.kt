package atom.core

import atom.core.agent.Agent
import atom.core.agent.AgentConfig
import atom.core.agent.AgentEvent
import atom.core.agent.GroundedQuotes
import atom.core.agent.MadeUpData
import atom.core.llm.ChatMessage
import atom.core.llm.FinishReason
import atom.core.llm.LlmEvent
import atom.core.llm.ToolCall
import atom.core.llm.ToolSpec
import atom.core.tool.Risk
import atom.core.tool.Tool
import atom.core.tool.ToolContext
import atom.core.tool.ToolRegistry
import atom.core.tool.ToolResult
import atom.core.tool.schema
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Quotes about the phone's data come from what was read; "what was my last notification?" is answered by ATOM. */
class GroundedQuotesTest {
    private val shade = "2 notifications:\njust now Shell: Dinner — Pizza at 8\n3 h ago WhatsApp: Priya — See you"

    @Test
    fun quotesNotInWhatWasReadAreFound() {
        val answer = "My last notification was from WhatsApp at 09:00, saying \"I'm on my way\"."
        assertEquals(listOf("I'm on my way"), GroundedQuotes.ungrounded(answer, listOf(shade)))
        assertEquals(listOf("Call me"), GroundedQuotes.ungrounded("It says “Call me”.", listOf(shade)))
    }

    @Test
    fun quotesFromTheReadOrTheRequestPass() {
        // Case, curly quotes, dashes and spacing do not matter; a part of a line is enough.
        assertEquals(emptyList(), GroundedQuotes.ungrounded("It was \"Dinner - Pizza at 8\".", listOf(shade)))
        assertEquals(emptyList(), GroundedQuotes.ungrounded("Shell said “pizza  at 8.”", listOf(shade)))
        assertEquals(emptyList(), GroundedQuotes.ungrounded("You asked about \"my last one\".", listOf(shade, "what was \"my last one\"?")))
        assertEquals(emptyList(), GroundedQuotes.ungrounded("No quotes here.", listOf(shade)))
    }

    @Test
    fun theNewestItemIsTheFirstLineAfterTheHeader() {
        assertEquals("just now Shell: Dinner — Pizza at 8", GroundedQuotes.newest(shade))
        assertTrue("just now Shell: Dinner — Pizza at 8" in GroundedQuotes.note(listOf("I'm on my way"), GroundedQuotes.newest(shade)))
    }

    @Test
    fun atomAnswersTheLastNotificationItself() {
        assertEquals("Your last notification (just now): Shell: Dinner — Pizza at 8", MadeUpData.answerFor("What was my last notification about?", "notifications_current", shade))
        // Other requests and other tools go to the model.
        assertNull(MadeUpData.answerFor("What did I miss?", "notifications_current", shade))
        assertNull(MadeUpData.answerFor("What was my last notification about?", "device_status", shade))
        assertNull(MadeUpData.answerFor("What was my last notification about?", "notifications_current", "No notifications are showing."))
        // A named app with nothing showing gets the whole list under a note line; the note is not the answer.
        assertEquals(
            "Your last notification (just now): Shell: Dinner — Pizza at 8",
            MadeUpData.answerFor("What was my last notification about?", "notifications_current", "Nothing from that app is showing. Every notification:\n$shade"),
        )
    }

    private class Shade : Tool {
        var runs = 0
        override val spec = ToolSpec("notifications_current", "Current notifications.", schema { string("app", "a") })
        override val risk = Risk.Read
        override suspend fun run(args: JsonObject, ctx: ToolContext): ToolResult {
            runs++
            return ToolResult.sensitive("2 notifications:\njust now Shell: Dinner — Pizza at 8\n3 h ago WhatsApp: Priya — See you")
        }
    }

    private fun say(text: String) = listOf(LlmEvent.TextDelta(text), LlmEvent.Finished(FinishReason.Stop))

    private val read = listOf(LlmEvent.ToolCallReady(ToolCall("c1", "notifications_current", "{}")), LlmEvent.Finished(FinishReason.ToolCalls))

    @Test
    fun aMadeUpQuoteAfterAReadGoesBackOnceWithTheNewestItem() = runTest {
        val engine = ScriptedEngine(listOf(read, say("From WhatsApp: \"I'm on my way\"."), say("Shell: Dinner, Pizza at 8.")))
        val events = Agent(engine, ToolRegistry(listOf(Shade())), AgentConfig("m", "system"))
            .run(listOf(ChatMessage.user("Anything from my notifications?")), FixedContext()).toList()
        val note = engine.requests[2].messages.last().text
        assertTrue("\"I'm on my way\"" in note && "Pizza at 8" in note, note)
        assertEquals("Shell: Dinner, Pizza at 8.", events.filterIsInstance<AgentEvent.Done>().single().finalText)
    }

    @Test
    fun afterAtomReadsTheShadeItselfItAnswersTheLastNotification() = runTest {
        val tool = Shade()
        val engine = ScriptedEngine(listOf(say("*Fetching notifications...*\n- [App Name] - Title: \"Notification Title\"")))
        val events = Agent(engine, ToolRegistry(listOf(tool)), AgentConfig("m", "system"))
            .run(listOf(ChatMessage.user("What was my last notification about?")), FixedContext()).toList()
        assertEquals(1, tool.runs)
        assertEquals(1, engine.requests.size)
        assertEquals("Your last notification (just now): Shell: Dinner — Pizza at 8", events.filterIsInstance<AgentEvent.Done>().single().finalText)
    }
}
