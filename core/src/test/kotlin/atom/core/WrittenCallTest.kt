package atom.core

import atom.core.agent.Agent
import atom.core.agent.AgentConfig
import atom.core.agent.AgentEvent
import atom.core.agent.ToolSyntax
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
import kotlin.test.assertTrue

/** A tool that changes something, written out as text instead of called, goes back to the model once to call it. */
class WrittenCallTest {
    private val names = listOf("set_timer", "set_alarm", "alarms_and_timers")

    @Test
    fun commandsAndJsonCallsAreSeen() {
        assertEquals(setOf("set_timer"), ToolSyntax.written("I have set a 5-minute timer.\n\n`set_timer seconds=300`", names))
        assertEquals(setOf("set_timer"), ToolSyntax.written("Done: set_timer(seconds=300)", names))
        assertEquals(setOf("set_timer"), ToolSyntax.written("{\"name\": \"set_timer\", \"arguments\": {\"seconds\": 300}}", names))
        assertEquals(setOf("set_alarm"), ToolSyntax.written("Use set_alarm hour=7 minute=30 to change it.", names))
    }

    @Test
    fun plainAnswersAndBareNamesAreLeftAlone() {
        assertEquals(emptySet(), ToolSyntax.written("I've set a timer for 5 minutes. It ends at 09:05.", names))
        assertEquals(emptySet(), ToolSyntax.written("The set_timer step worked.", names))
        assertEquals(emptySet(), ToolSyntax.written("", names))
    }

    private class Timer : Tool {
        var runs = 0
        override val spec = ToolSpec("set_timer", "Start a timer.", schema { integer("seconds", "s") })
        override val risk = Risk.Act
        override suspend fun run(args: JsonObject, ctx: ToolContext): ToolResult {
            runs++
            return ToolResult.ok("Timer for 5 min started in the clock app.")
        }
    }

    private fun say(text: String) = listOf(LlmEvent.TextDelta(text), LlmEvent.Finished(FinishReason.Stop))

    private val call = listOf(LlmEvent.ToolCallReady(ToolCall("c1", "set_timer", "{\"seconds\":300}")), LlmEvent.Finished(FinishReason.ToolCalls))

    @Test
    fun aWrittenCallIsSentBackOnceAndThenRuns() = runTest {
        val tool = Timer()
        val engine = ScriptedEngine(listOf(say("I have set a 5-minute timer. `set_timer seconds=300`"), call, say("A 5-minute timer is running.")))
        val events = Agent(engine, ToolRegistry(listOf(tool)), AgentConfig("m", "system"))
            .run(listOf(ChatMessage.user("Set a 5-minute timer.")), FixedContext()).toList()
        assertEquals(1, tool.runs)
        assertTrue(ToolSyntax.writtenNote(listOf("set_timer")) in engine.requests[1].messages.last().text)
        assertEquals("A 5-minute timer is running.", events.filterIsInstance<AgentEvent.Done>().single().finalText)
    }

    @Test
    fun aToolThatAlreadyRanIsNotSentBack() = runTest {
        val tool = Timer()
        val engine = ScriptedEngine(listOf(call, say("Timer started. To stop it early, use `set_timer seconds=0`.")))
        Agent(engine, ToolRegistry(listOf(tool)), AgentConfig("m", "system"))
            .run(listOf(ChatMessage.user("Set a 5-minute timer.")), FixedContext()).toList()
        assertEquals(2, engine.requests.size)
        assertEquals(1, tool.runs)
    }
}
