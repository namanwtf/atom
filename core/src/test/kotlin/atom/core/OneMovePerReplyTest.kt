package atom.core

import atom.core.agent.Agent
import atom.core.agent.AgentConfig
import atom.core.agent.AgentEvent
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
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** A reply that taps a whole plan at once runs only up to its first screen move; the rest waits for the model to look. */
class OneMovePerReplyTest {

    private class Phone {
        val done = ArrayList<String>()

        inner class Act(name: String, private val reply: String, private val fail: Boolean = false) : Tool {
            override val spec = ToolSpec(name, name, schema { string("id", "element") })
            override val risk = Risk.Act
            override val usesPhoneUi = true
            override suspend fun run(args: JsonObject, ctx: ToolContext): ToolResult {
                done += spec.name + " " + (args["id"]?.jsonPrimitive?.content ?: args["text"]?.jsonPrimitive?.content)
                return if (fail) ToolResult.error("Unknown element id") else ToolResult.ok(reply)
            }
        }

        inner class Look : Tool {
            override val spec = ToolSpec("read_screen", "read", schema())
            override val risk = Risk.Read
            override val usesPhoneUi = true
            override suspend fun run(args: JsonObject, ctx: ToolContext): ToolResult {
                done += "read_screen"
                return ToolResult.ok("app: notes\nn1 \"Checklist\" click")
            }
        }

        fun registry(failTap: Boolean = false) = ToolRegistry(
            listOf(
                Act("tap", "Outcome: done. Tapped; screen settled.", fail = failTap),
                Act("type_text", "Outcome: done. Typed; screen settled."),
                Look(),
            ),
        )
    }

    private fun turn(vararg calls: Pair<String, String>) =
        calls.mapIndexed { i, (name, args) -> LlmEvent.ToolCallReady(ToolCall("c$i", name, args)) } + LlmEvent.Finished(FinishReason.ToolCalls)

    private val answer = listOf(LlmEvent.TextDelta("Done."), LlmEvent.Finished(FinishReason.Stop))

    @Test
    fun aTapStopsTheRestOfTheReply() = runTest {
        val phone = Phone()
        val engine = ScriptedEngine(
            listOf(
                turn("tap" to """{"id":"n5"}""", "tap" to """{"id":"n4"}""", "tap" to """{"id":"n6"}"""),
                answer,
            ),
        )
        val events = Agent(engine, phone.registry(), AgentConfig("m", "system"))
            .run(listOf(ChatMessage.user("make a checklist")), FixedContext()).toList()
        assertEquals(listOf("tap n5"), phone.done)
        val finished = events.filterIsInstance<AgentEvent.ToolFinished>()
        assertEquals(3, finished.size)
        assertEquals(Agent.NOT_RUN_AFTER_MOVE, finished[1].result.text)
        assertEquals(Agent.NOT_RUN_AFTER_MOVE, finished[2].result.text)
        // The model sees why, next to each call it made.
        assertTrue(engine.requests[1].messages.count { Agent.NOT_RUN_AFTER_MOVE in it.text } == 2)
    }

    @Test
    fun typingIntoSeveralFieldsThenOneTapAllRun() = runTest {
        val phone = Phone()
        val engine = ScriptedEngine(
            listOf(
                turn(
                    "type_text" to """{"id":"n2","text":"Groceries"}""",
                    "type_text" to """{"id":"n3","text":"milk"}""",
                    "tap" to """{"id":"n7"}""",
                    "read_screen" to "{}",
                ),
                answer,
            ),
        )
        Agent(engine, phone.registry(), AgentConfig("m", "system")).run(listOf(ChatMessage.user("make a note")), FixedContext()).toList()
        // Looking at the screen after the tap is not a move, so it still runs.
        assertEquals(listOf("type_text n2", "type_text n3", "tap n7", "read_screen"), phone.done)
    }

    @Test
    fun typingAfterATapWaits() = runTest {
        val phone = Phone()
        val engine = ScriptedEngine(listOf(turn("tap" to """{"id":"n2"}""", "type_text" to """{"id":"n4","text":"Packing"}"""), answer))
        Agent(engine, phone.registry(), AgentConfig("m", "system")).run(listOf(ChatMessage.user("make a note")), FixedContext()).toList()
        assertEquals(listOf("tap n2"), phone.done)
    }

    @Test
    fun aTapThatFailedDoesNotHoldBackTheNextStep() = runTest {
        val phone = Phone()
        val engine = ScriptedEngine(listOf(turn("tap" to """{"id":"n9"}""", "type_text" to """{"text":"Packing"}"""), answer))
        Agent(engine, phone.registry(failTap = true), AgentConfig("m", "system"))
            .run(listOf(ChatMessage.user("make a note")), FixedContext()).toList()
        assertEquals(listOf("tap n9", "type_text Packing"), phone.done)
    }
}
