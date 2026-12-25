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
            // Phone test e, run 51821533135: the answer ended here, and no scheduled task was made.
            "I will create a scheduled task to remind you to drink water at 9:00 AM every day.\nI will now create the scheduled task.",
            "Next I'll set it up for 9:00 every weekday.",
        ).forEach { assertTrue(PendingStep.announced(it), it) }
    }

    @Test
    fun ordinaryAnswersAreLeftAlone() {
        listOf(
            "Done. Network & internet is open.",
            "Let me know if you need anything else.",
            "I'll remind you at 9.",
            "I created the scheduled task. It runs every day at 9:00.",
            "Done: the reminder is saved. Let me know if you want to change it.",
            "I tapped Save and the note is stored.",
            // A plan said early on, then the result: only the end counts.
            "I will open Settings first. Then I tapped Wi-Fi. It is on now. Anything else?",
            "",
        ).forEach { assertFalse(PendingStep.announced(it), it) }
    }

    @Test
    fun askingWhetherToGoAheadIsSeen() {
        listOf(
            // The phone test model, asked "Every day at 9am remind me to drink water."
            "I will create an automation to remind you to drink water at 9:00 AM every day. \n\nI will use the " +
                "`automation_create` function to set this up. \n\nWould you like me to proceed with creating the automation? " +
                "If so, I will set it up now.",
            "Shall I go ahead?",
            "Do you want me to do it now?",
            "I can turn on Wi-Fi for you. Should I proceed?",
        ).forEach { assertTrue(PendingStep.askedToProceed(it), it) }
        listOf(
            "Should I call or text?",
            "Would you like me to read it aloud?",
            "Done. Want anything else?",
            "Which Sam do you mean, Sam Lee or Sam Park?",
            // ATOM asks before these itself.
            "The order is in the cart. Shall I go ahead with the payment?",
            "Should I proceed and delete all 40 photos?",
            "",
        ).forEach { assertFalse(PendingStep.askedToProceed(it), it) }
    }

    @Test
    fun aRunThatAsksWhetherToGoAheadIsSentBackToDoIt() = runTest {
        val taps = Taps()
        val engine = ScriptedEngine(
            listOf(
                say("I can turn on Wi-Fi for you. Should I proceed?"),
                listOf(LlmEvent.ToolCallReady(ToolCall("c1", "tap", """{"id":"Wi-Fi"}""")), LlmEvent.Finished(FinishReason.ToolCalls)),
                say("Wi-Fi is on."),
            ),
        )
        val events = Agent(engine, ToolRegistry(listOf(taps)), AgentConfig("m", "system"))
            .run(listOf(ChatMessage.user("turn on wifi")), FixedContext()).toList()
        assertEquals(1, taps.done.size)
        assertTrue(PendingStep.PROCEED_NOTE in engine.requests[1].messages.last().text)
        assertEquals("Wi-Fi is on.", events.filterIsInstance<AgentEvent.Done>().single().finalText)
    }

    @Test
    fun askingAgainAfterAFailedToolIsSentBackOnceMore() = runTest {
        val taps = Taps()
        val tap = listOf(LlmEvent.ToolCallReady(ToolCall("c1", "tap", """{"id":"Save"}""")), LlmEvent.Finished(FinishReason.ToolCalls))
        val tap2 = listOf(LlmEvent.ToolCallReady(ToolCall("c2", "tap", """{"id":"Save"}""")), LlmEvent.Finished(FinishReason.ToolCalls))
        val engine = ScriptedEngine(listOf(say("Shall I go ahead?"), tap, say("That did not work. Should I proceed?"), tap2, say("Saved.")))
        val events = Agent(engine, ToolRegistry(listOf(taps)), AgentConfig("m", "system"))
            .run(listOf(ChatMessage.user("save it")), FixedContext()).toList()
        assertEquals(2, taps.done.size)
        assertEquals("Saved.", events.filterIsInstance<AgentEvent.Done>().single().finalText)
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
