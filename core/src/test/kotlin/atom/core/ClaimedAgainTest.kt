package atom.core

import atom.core.agent.Agent
import atom.core.agent.AgentConfig
import atom.core.agent.AgentEvent
import atom.core.agent.ClaimedAction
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

/**
 * The phone test "a 5-minute timer": the model read the alarms three times, then said "I have set a 5-minute timer"
 * and never called set_timer. Sent back once; claimed again, the user is told plainly it did not happen.
 */
class ClaimedAgainTest {
    private class Alarms : Tool {
        var runs = 0
        override val spec = ToolSpec("alarms_and_timers", "Next alarm and running timers.", schema { string("x", "unused") })
        override val risk = Risk.Read
        override suspend fun run(args: JsonObject, ctx: ToolContext): ToolResult {
            runs++
            return ToolResult.ok("next alarm: Wed 23 Dec 2026 07:30; running timers started by ATOM: none")
        }
    }

    private class Timer : Tool {
        var runs = 0
        override val spec = ToolSpec("set_timer", "Start a timer.", schema { string("seconds", "length") })
        override val risk = Risk.Act
        override suspend fun run(args: JsonObject, ctx: ToolContext): ToolResult {
            runs++
            return ToolResult.ok("Timer 5:00 started.")
        }
    }

    private val claim = "I have set a 5-minute timer. It will start in 5 minutes. Here is how it looks:\n\n" +
        "- Timer label: 5-Minute Timer\n- Duration: 5 minutes\n\nIs there anything else you would like to do?"

    private fun say(text: String) = listOf(LlmEvent.TextDelta(text), LlmEvent.Finished(FinishReason.Stop))

    private fun readAlarms(id: String) =
        listOf(LlmEvent.ToolCallReady(ToolCall(id, "alarms_and_timers", "{}")), LlmEvent.Finished(FinishReason.ToolCalls))

    @Test
    fun readingTheAlarmsThreeTimesThenClaimingTheTimerNeverReachesTheUser() = runTest {
        val alarms = Alarms()
        val timer = Timer()
        val engine = ScriptedEngine(listOf(readAlarms("c1"), readAlarms("c2"), readAlarms("c3"), say(claim), say(claim)))
        val events = Agent(engine, ToolRegistry(listOf(alarms, timer)), AgentConfig("m", "system"))
            .run(listOf(ChatMessage.user("Now start a 5-minute timer.")), FixedContext()).toList()
        assertEquals(3, alarms.runs)
        assertEquals(0, timer.runs)
        // The first claim went back with the note naming set_timer.
        assertTrue(engine.requests[4].messages.last().text == ClaimedAction.note("set_timer"))
        val done = events.filterIsInstance<AgentEvent.Done>().single()
        assertEquals(ClaimedAction.honest("set_timer"), done.finalText)
        assertFalse("I have set" in done.finalText)
    }

    @Test
    fun afterTheNoteARealCallEndsNormally() = runTest {
        val timer = Timer()
        val start = listOf(LlmEvent.ToolCallReady(ToolCall("t1", "set_timer", "{\"seconds\":\"300\"}")), LlmEvent.Finished(FinishReason.ToolCalls))
        val engine = ScriptedEngine(listOf(readAlarms("c1"), say(claim), start, say("I have set a 5-minute timer.")))
        val events = Agent(engine, ToolRegistry(listOf(Alarms(), timer)), AgentConfig("m", "system"))
            .run(listOf(ChatMessage.user("Now start a 5-minute timer.")), FixedContext()).toList()
        assertEquals(1, timer.runs)
        val done = events.filterIsInstance<AgentEvent.Done>().single()
        assertTrue(done.finalText.startsWith("I have set a 5-minute timer."), done.finalText)
    }

    @Test
    fun theHonestAnswerNamesWhatDidNotHappen() {
        assertEquals("I didn't manage to set the timer. Please try again, or tell me exactly what to set.", ClaimedAction.honest("set_timer"))
        assertEquals("I didn't manage to send the message. Please try again, or tell me exactly what to do.", ClaimedAction.honest("send_message"))
        assertEquals("I didn't manage to add the event. Please try again, or tell me exactly what to do.", ClaimedAction.honest("calendar_create"))
    }

    @Test
    fun aReadToolNeverCountsAsDoingIt() {
        val clock = setOf("set_alarm", "set_timer", "alarms_and_timers", "change_alarm")
        assertEquals("set_timer", ClaimedAction.unrun(claim, clock, setOf("alarms_and_timers")))
        assertEquals("set_alarm", ClaimedAction.unrun("I've set an alarm for 7:30.", clock, setOf("alarms_and_timers")))
    }
}
