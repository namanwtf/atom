package atom.core

import atom.core.agent.Agent
import atom.core.agent.AgentConfig
import atom.core.agent.AgentEvent
import atom.core.agent.Recipients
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
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * Asked only to call someone, a run that is about to end without phone_call is sent back once to call. On the test
 * phone the small model, asked "Call 5551234", read a skill named phone_call, found none and wrote about making one.
 */
class CallNudgeTest {

    /** Plays the turns in order: "call:<name> <json>" for a tool call, else text. */
    private class Script(private val turns: List<String>) : LlmEngine {
        val requests = mutableListOf<LlmRequest>()
        override val id = "call-nudge-test"
        override val capabilities = EngineCapabilities(nativeToolCalls = true, vision = false, contextWindow = 32_000, onDevice = false)

        override fun stream(request: LlmRequest): Flow<LlmEvent> = flow {
            requests += request
            val t = turns[minOf(requests.size - 1, turns.lastIndex)]
            if (t.startsWith("call:")) {
                val name = t.removePrefix("call:").substringBefore(' ')
                emit(LlmEvent.ToolCallReady(ToolCall("c${requests.size}", name, t.substringAfter(' ', "{}"))))
                emit(LlmEvent.Finished(FinishReason.ToolCalls))
            } else {
                if (t.isNotEmpty()) emit(LlmEvent.TextDelta(t))
                emit(LlmEvent.Finished(FinishReason.Stop))
            }
        }
    }

    private class PhoneCall : Tool {
        var runs = 0
        override val spec = ToolSpec("phone_call", "Call a contact or number.", schema())
        override val risk = Risk.Act
        override suspend fun run(args: JsonObject, ctx: ToolContext): ToolResult {
            runs++
            return ToolResult.ok("Outcome: done. Calling 5551234: the call screen is showing.")
        }
    }

    private class SkillRead : Tool {
        override val spec = ToolSpec("skill_read", "Read a skill.", schema())
        override val risk = Risk.Read
        override suspend fun run(args: JsonObject, ctx: ToolContext): ToolResult =
            ToolResult.error("No skill named \"phone_call\". Installed: skill-creator.")
    }

    private val ctx = object : ToolContext {
        override val taskId = "call"
        override suspend fun confirm(action: String) = true
    }

    private fun agent(engine: LlmEngine, call: PhoneCall) =
        Agent(engine, ToolRegistry(listOf(call, SkillRead())), AgentConfig(model = "m", systemPrompt = "sys", maxSteps = 8))

    private val ask = listOf(ChatMessage.user("Call 5551234\n\n[Current time: 05:21]"))

    private fun nudged(engine: Script) =
        engine.requests.flatMap { it.messages }.distinct().count { Recipients.callNotMade("5551234") == it.text }

    @Test
    fun aReplyInWordsAfterAFailedStepIsSentBackToCall() = runTest {
        val call = PhoneCall()
        val engine = Script(
            listOf(
                """call:skill_read {"name": "phone_call"}""",
                "I need to install the phone_call skill to make the call.",
                """call:phone_call {"to": "5551234"}""",
                "Calling 5551234.",
            ),
        )
        val events = agent(engine, call).run(ask, ctx).toList()
        assertEquals(1, call.runs, "sent back, the model called")
        assertEquals(1, nudged(engine))
        assertEquals("Calling 5551234.", assertIs<AgentEvent.Done>(events.last()).finalText)
    }

    @Test
    fun aReplyWithNoWordsIsSentBackToCallBeforeAskingForAnAnswer() = runTest {
        val call = PhoneCall()
        val engine = Script(listOf("""call:skill_read {"name": "phone_call"}""", "", """call:phone_call {"to": "5551234"}""", "Calling 5551234."))
        agent(engine, call).run(ask, ctx).toList()
        assertEquals(1, call.runs)
        assertEquals(1, nudged(engine))
    }

    @Test
    fun aStepWithAToolThatIsNotThereStillEndsInTheCall() = runTest {
        val call = PhoneCall()
        val engine = Script(
            listOf(
                """call:skill_write {"name": "phone_call"}""",
                "Creating the skill will take a moment. </tool_response>",
                """call:phone_call {"to": "5551234"}""",
                "Calling 5551234.",
            ),
        )
        agent(engine, call).run(ask, ctx).toList()
        assertEquals(1, call.runs)
        assertEquals(1, nudged(engine))
    }

    @Test
    fun withTheGroupsPreloadedAsInTheAppTheReplyIsStillSentBack() = runTest {
        val call = PhoneCall()
        val engine = Script(listOf("""call:skill_read {"name": "phone_call"}""", "I need to install the phone_call skill.", """call:phone_call {"to": "5551234"}""", "Calling."))
        val preloaded = ToolCall("p1", "enable_tools", "{\"groups\":\"messages\"}") to ToolResult.ok("Loaded for this task:\n- messages: phone_call")
        agent(engine, call).run(ask, ctx, atom.core.agent.RunControl.None, preloaded = preloaded).toList()
        assertEquals(1, call.runs)
        assertEquals(1, nudged(engine))
    }

    @Test
    fun theModelIsSentBackOnlyOnce() = runTest {
        val call = PhoneCall()
        val engine = Script(listOf("Should I call or text?"))
        val events = agent(engine, call).run(ask, ctx).toList()
        assertEquals(0, call.runs)
        assertEquals(1, nudged(engine))
        assertTrue(engine.requests.size <= 3)
        assertIs<AgentEvent.Done>(events.last())
    }
}
