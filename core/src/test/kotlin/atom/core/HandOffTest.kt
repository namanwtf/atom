package atom.core

import atom.core.agent.Agent
import atom.core.agent.AgentConfig
import atom.core.agent.AgentEvent
import atom.core.agent.PendingStep
import atom.core.agent.RunControl
import atom.core.llm.ChatMessage
import atom.core.llm.EngineCapabilities
import atom.core.llm.FinishReason
import atom.core.llm.LlmEngine
import atom.core.llm.LlmEvent
import atom.core.llm.LlmRequest
import atom.core.llm.ToolCall
import atom.core.llm.ToolSpec
import atom.core.tool.Risk
import atom.core.tool.Tool
import atom.core.tool.ToolContext
import atom.core.tool.ToolRegistry
import atom.core.tool.ToolResult
import atom.core.tool.schema
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** A run operating the phone that ends by asking the user to tap something is sent back once to tap it itself. */
class HandOffTest {

    @Test
    fun stepsLeftToTheUserAreSeen() {
        listOf(
            "Submitted, unconfirmed. The note window was opened, but the checklist items are not added yet. Please tap the checklist button again to confirm the action.",
            "The form is filled in. You need to press Save.",
            "Almost there: you'll need to tap OK to finish.",
            "You should now select the Groceries note.",
            "Please type the text in the note.",
        ).forEach { assertTrue(PendingStep.handedOff(it), it) }
    }

    @Test
    fun stepsThatNeedTheUserOrOrdinaryAnswersAreLeftAlone() {
        listOf(
            "Done. The note Groceries is saved.",
            "Please type your password to sign in.",
            "Please enter the verification code from the SMS.",
            "The order is ready. Please tap Pay to confirm the payment.",
            "Please allow the permission prompt so I can read your contacts.",
            "Please use your fingerprint to unlock.",
            "You can open it from the home screen.",
            "Let me know if you need anything else.",
            // Said early on, then the result: only the end counts.
            "Please tap Save, I thought. I tapped it myself. The note is saved. Anything else?",
            "",
        ).forEach { assertFalse(PendingStep.handedOff(it), it) }
    }

    /** Plays the turns in order: "call:<name> <json>" for a tool call, else text. */
    private class Script(private val turns: List<String>) : LlmEngine {
        val requests = mutableListOf<LlmRequest>()
        override val id = "handoff-test"
        override val capabilities = EngineCapabilities(nativeToolCalls = true, vision = false, contextWindow = 32_000, onDevice = false)

        override fun stream(request: LlmRequest): Flow<LlmEvent> = flow {
            requests += request
            val t = turns[minOf(requests.size - 1, turns.lastIndex)]
            if (t.startsWith("call:")) {
                val name = t.removePrefix("call:").substringBefore(' ')
                emit(LlmEvent.ToolCallReady(ToolCall("c${requests.size}", name, t.substringAfter(' ', "{}"))))
                emit(LlmEvent.Finished(FinishReason.ToolCalls))
            } else {
                emit(LlmEvent.TextDelta(t))
                emit(LlmEvent.Finished(FinishReason.Stop))
            }
        }
    }

    private class Tap : Tool {
        var runs = 0
        override val spec = ToolSpec("tap", "tap", schema())
        override val risk = Risk.Act
        override val usesPhoneUi = true
        override suspend fun run(args: JsonObject, ctx: ToolContext): ToolResult {
            runs++
            return ToolResult.ok("Outcome: done. Tapped n5 \"Checklist\"; screen settled; foreground: org.fossify.notes.")
        }
    }

    private val ctx = object : ToolContext {
        override val taskId = "handoff"
        override suspend fun confirm(action: String) = true
    }

    private val screen = object : RunControl {
        override suspend fun finalState() = "app in front: org.fossify.notes\n- \"Groceries\" (540,300)"
    }

    private fun agent(engine: LlmEngine, tap: Tap) =
        Agent(engine, ToolRegistry(listOf(tap)), AgentConfig(model = "m", systemPrompt = "sys", maxSteps = 8))

    private val ask = listOf(ChatMessage.user("Make a checklist called Groceries in the Notes app."))

    @Test
    fun aRunThatAsksTheUserToTapIsSentBackOnce() = runTest {
        val engine = Script(
            listOf(
                """call:tap {"id": "n2"}""",
                "The note is open. Please tap the checklist button to add items.",
                """call:tap {"id": "n5"}""",
                "The checklist Groceries is saved.",
                "VERIFIED: the checklist is there",
            ),
        )
        val tap = Tap()
        val events = agent(engine, tap).run(ask, ctx, screen).toList()
        assertEquals(2, tap.runs, "the model was sent back and tapped itself")
        assertTrue(PendingStep.HANDOFF_NOTE in engine.requests[2].messages.last().text)
        val done = assertIs<AgentEvent.Done>(events.last())
        assertEquals("The checklist Groceries is saved.", done.finalText)
    }

    @Test
    fun aRunThatDidNotOperateThePhoneIsLeftAlone() = runTest {
        // "How do I…": steps for the user to follow, nothing done on the phone.
        val engine = Script(listOf("Open Notes, then please tap the plus button and choose Checklist."))
        val events = agent(engine, Tap()).run(listOf(ChatMessage.user("How do I make a checklist in Notes?")), ctx, screen).toList()
        assertEquals(1, engine.requests.size)
        assertIs<AgentEvent.Done>(events.last())
    }

    @Test
    fun theModelIsSentBackAtMostOnce() = runTest {
        val engine = Script(listOf("""call:tap {"id": "n2"}""", "Please tap Save.", "Please tap Save.", "Please tap Save.", "Please tap Save."))
        agent(engine, Tap()).run(ask, ctx, screen).toList()
        assertEquals(1, engine.requests.flatMap { it.messages }.distinct().count { PendingStep.HANDOFF_NOTE in it.text })
    }
}
