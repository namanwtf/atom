package atom.core

import atom.core.agent.Agent
import atom.core.agent.AgentConfig
import atom.core.agent.AgentEvent
import atom.core.agent.PendingStep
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
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** An answer that only announces the next phone step goes back to the model once, to take it or to answer. */
class PendingStepTest {
    @Test
    fun anAnnouncedStepIsSeen() {
        listOf(
            "I have opened the Settings app. Next, I will help you navigate to Network & internet settings.\n\nI will tap on \"Network & internet\" now.",
            "Settings is open. Let me tap Network & internet.",
            "I'll now open the Wi-Fi page.",
            "Now I will scroll down to find Battery.",
            "I need to tap the Save button.",
            "Tapping on \"Network & internet\" in Settings.",
            "Tapped the profile picture. Now we will go back to Settings. Please confirm.",
            "Tapped \"Profile picture\" but the app may have changed the screen. Let's read the screen to see the actual state before proceeding.",
        ).forEach { assertTrue(PendingStep.announced(it), it) }
    }

    @Test
    fun ordinaryAnswersAreLeftAlone() {
        listOf(
            "Done. Network & internet is open.",
            "Let me know if you need anything else.",
            "I'll remind you at 9.",
            "I tapped Save and the note is stored.",
            // A plan said early on, then the result: only the end counts.
            "I will open Settings first. Then I tapped Wi-Fi. It is on now. Anything else?",
            "",
        ).forEach { assertFalse(PendingStep.announced(it), it) }
    }

    private class Taps : Tool {
        val done = ArrayList<String>()
        override val spec = ToolSpec("tap", "Taps.", schema { string("id", "i") })
        override val risk = Risk.Read
        override suspend fun run(args: JsonObject, ctx: ToolContext): ToolResult {
            done += args.toString()
            return ToolResult.ok("Outcome: done. Tapped.")
        }
    }

    private fun say(text: String) = listOf(LlmEvent.TextDelta(text), LlmEvent.Finished(FinishReason.Stop))

    @Test
    fun theModelIsSentBackOnceToTakeTheStep() = runTest {
        val taps = Taps()
        val engine = ScriptedEngine(
            listOf(
                say("Settings is open. I will tap Network & internet now."),
                listOf(LlmEvent.ToolCallReady(ToolCall("c1", "tap", """{"id":"Network & internet"}""")), LlmEvent.Finished(FinishReason.ToolCalls)),
                say("Network & internet is open."),
            ),
        )
        val events = Agent(engine, ToolRegistry(listOf(taps)), AgentConfig("m", "system"))
            .run(listOf(ChatMessage.user("open network settings")), FixedContext()).toList()
        assertEquals(1, taps.done.size)
        assertTrue(PendingStep.NOTE in engine.requests[1].messages.last().text)
        val done = events.filterIsInstance<AgentEvent.Done>().single()
        assertFalse("I will tap" in done.finalText, done.finalText)
    }

    @Test
    fun onlyOnce() = runTest {
        val engine = ScriptedEngine(listOf(say("I will tap Save now.")))
        val events = Agent(engine, ToolRegistry(listOf(Taps())), AgentConfig("m", "system"))
            .run(listOf(ChatMessage.user("save it")), FixedContext()).toList()
        assertEquals(1, engine.requests.count { r -> r.messages.any { PendingStep.NOTE in it.text } })
        assertEquals(1, events.filterIsInstance<AgentEvent.Done>().size)
    }
}
