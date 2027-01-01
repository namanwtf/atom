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
        val args = mutableListOf<String>()
        override val spec = ToolSpec("set_timer", "Start a timer.", schema { integer("seconds", "length") })
        override val risk = Risk.Act
        override suspend fun run(args: JsonObject, ctx: ToolContext): ToolResult {
            runs++
            this.args += args.toString()
            return ToolResult.ok("Timer for 5 min started in the clock app; it ends at Tue 22 Dec 2026 09:06.")
        }
    }

    private val claim = "I have set a 5-minute timer. It will start in 5 minutes. Here is how it looks:\n\n" +
        "- Timer label: 5-Minute Timer\n- Duration: 5 minutes\n\nIs there anything else you would like to do?"

    private fun say(text: String) = listOf(LlmEvent.TextDelta(text), LlmEvent.Finished(FinishReason.Stop))

    private fun readAlarms(id: String) =
        listOf(LlmEvent.ToolCallReady(ToolCall(id, "alarms_and_timers", "{}")), LlmEvent.Finished(FinishReason.ToolCalls))

    @Test
    fun theXCaseAlarmTurnThenAFiveMinuteTimerIsSetByAtomItself() = runTest {
        // Phone test x, run 51057997246: the alarm turn first, then "Set a timer for 5 minutes."; the model read the
        // alarms twice and claimed the timer twice. ATOM now sets it from the user's words and answers from the result.
        val alarms = Alarms()
        val timer = Timer()
        val history = listOf(
            ChatMessage.user("Set an alarm for 7:30 am."),
            ChatMessage.assistant("I've set an alarm for 7:30 AM. It's the next alarm and will remind you to start your morning routine."),
            ChatMessage.user("Set a timer for 5 minutes.\n\n[Current time: 09:01]"),
        )
        val engine = ScriptedEngine(listOf(readAlarms("c1"), readAlarms("c2"), say(claim), say(claim)))
        val events = Agent(engine, ToolRegistry(listOf(alarms, timer)), AgentConfig("m", "system")).run(history, FixedContext()).toList()
        assertEquals(2, alarms.runs)
        assertEquals(1, timer.runs)
        assertEquals("{\"seconds\":300}", timer.args.single())
        // A visible step of its own, then the answer from the clock app's result, not the model's claim.
        assertTrue(events.filterIsInstance<AgentEvent.ToolFinished>().any { it.call.name == "set_timer" })
        assertEquals(4, engine.requests.size)
        val done = events.filterIsInstance<AgentEvent.Done>().single()
        assertEquals("I've set a timer for 5 minutes. It ends at Tue 22 Dec 2026 09:06.", done.finalText)
    }

    @Test
    fun theUsersOwnWordsGiveTheTimeOnlyWhenItIsPlain() {
        assertEquals("{\"seconds\":300}", ClaimedAction.ownArgs("set_timer", "Set a timer for 5 minutes."))
        assertEquals("{\"seconds\":300}", ClaimedAction.ownArgs("set_timer", "Now start a 5-minute timer."))
        assertEquals("{\"seconds\":5400}", ClaimedAction.ownArgs("set_timer", "timer for 1 hour 30 minutes"))
        assertEquals("{\"seconds\":1800}", ClaimedAction.ownArgs("set_timer", "a timer for half an hour please"))
        assertEquals("{\"seconds\":600}", ClaimedAction.ownArgs("set_timer", "Set a ten minute timer"))
        assertEquals("{\"hour\":7,\"minute\":30}", ClaimedAction.ownArgs("set_alarm", "Set an alarm for 7:30 am."))
        assertEquals("{\"hour\":7,\"minute\":30}", ClaimedAction.ownArgs("set_alarm", "alarm at 7:30"))
        assertEquals("{\"hour\":6,\"minute\":0}", ClaimedAction.ownArgs("set_alarm", "Wake me at 6"))
        assertEquals("{\"hour\":18,\"minute\":15}", ClaimedAction.ownArgs("set_alarm", "Set an alarm at 6:15 pm"))
        assertEquals("{\"hour\":0,\"minute\":0}", ClaimedAction.ownArgs("set_alarm", "alarm for 12 am"))
        // Not plain: no length, two lengths, a repeat, a bare hour that is not a wake-up, another number, other tools.
        assertEquals(null, ClaimedAction.ownArgs("set_timer", "Now start the timer I mentioned."))
        assertEquals(null, ClaimedAction.ownArgs("set_timer", "a timer for 5 minutes or 10 minutes"))
        assertEquals(null, ClaimedAction.ownArgs("set_timer", "Set 2 timers for 5 minutes"))
        assertEquals(null, ClaimedAction.ownArgs("set_timer", "Set an alarm for 5 minutes from now"))
        assertEquals(null, ClaimedAction.ownArgs("set_alarm", "Set an alarm at 7"))
        assertEquals(null, ClaimedAction.ownArgs("set_alarm", "alarm at 7:30 every weekday"))
        assertEquals(null, ClaimedAction.ownArgs("set_alarm", "alarm at 7:30 or 8:00"))
        assertEquals(null, ClaimedAction.ownArgs("set_alarm", "alarm at 25:00"))
        assertEquals(null, ClaimedAction.ownArgs("set_alarm", "Set a timer for 5 minutes"))
        assertEquals(null, ClaimedAction.ownArgs("send_message", "Text Priya I'm 5 minutes late"))
        assertEquals(null, ClaimedAction.ownArgs("set_timer", null))
    }

    @Test
    fun theAnswerComesFromTheClockAppsResult() {
        assertEquals("I've set an alarm for 07:30.", ClaimedAction.answerFrom("set_alarm", "{\"hour\":7,\"minute\":30}", "Alarm 07:30 set (verified: it is now the next alarm, Wed 23 Dec 2026 07:30).", false))
        val save = "Opened the clock app with 07:30 filled in; the user needs to tap Save (unconfirmed)."
        assertEquals(save, ClaimedAction.answerFrom("set_alarm", "{\"hour\":7,\"minute\":30}", save, false))
        assertEquals(ClaimedAction.honest("set_timer"), ClaimedAction.answerFrom("set_timer", "{\"seconds\":300}", "No clock app.", true))
    }

    @Test
    fun readingTheAlarmsThreeTimesThenClaimingTheTimerNeverReachesTheUser() = runTest {
        val alarms = Alarms()
        val timer = Timer()
        val engine = ScriptedEngine(listOf(readAlarms("c1"), readAlarms("c2"), readAlarms("c3"), say(claim), say(claim)))
        // The request does not say how long: ATOM cannot set it itself, so the answer says plainly it did not happen.
        val events = Agent(engine, ToolRegistry(listOf(alarms, timer)), AgentConfig("m", "system"))
            .run(listOf(ChatMessage.user("Now start the timer I mentioned.")), FixedContext()).toList()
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
        val start = listOf(LlmEvent.ToolCallReady(ToolCall("t1", "set_timer", "{\"seconds\":300}")), LlmEvent.Finished(FinishReason.ToolCalls))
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

    private class Fixed(name: String, private val text: String, private val error: Boolean) : Tool {
        var runs = 0
        val args = mutableListOf<String>()
        override val spec = ToolSpec(name, name, schema { string("x", "unused") })
        override val risk = Risk.Act
        override suspend fun run(args: JsonObject, ctx: ToolContext): ToolResult {
            runs++
            this.args += args.toString()
            return if (error) ToolResult.error(text) else ToolResult.ok(text)
        }
    }

    @Test
    fun theECaseTheRedirectsExactCallIsMadeByAtomRightAway() = runTest {
        // Phone test e, runs 53101733413 and 53115942350: automation_create answered with the exact
        // scheduled_task_create call, and the small model spent its slow replies saying it will make it. ATOM now
        // makes it right after that turn, as a visible step, and the model answers from the result.
        val redirect = "This is a reminder at a time, so it is a scheduled task, not an automation. Nothing was saved and the " +
            "user was not asked. Call scheduled_task_create now with these arguments: " +
            "{\"name\":\"Drink water\",\"schedule\":\"daily 09:00\",\"prompt\":\"Remind me to drink water\"}"
        val automation = Fixed("automation_create", redirect, error = true)
        val task = Fixed(
            "scheduled_task_create",
            "Created \"Drink water\" (Daily at 09:00), id 89d7702d. Next run: Tomorrow 09:00.\nTell the user in plain words: they " +
                "can pause, change or delete it under Scheduled Tasks in the menu, or just ask you. Never show the id or a tool name to the user.",
            error = false,
        )
        val answer = "Your daily reminder to drink water at 9:00 is set. You can change it under Scheduled Tasks in the menu."
        val engine = ScriptedEngine(
            listOf(
                listOf(
                    LlmEvent.ToolCallReady(ToolCall("c1", "automation_create", "{\"sentence\":\"When I wake up at 9:00 AM, remind me to drink water.\"}")),
                    LlmEvent.Finished(FinishReason.ToolCalls),
                ),
                say(answer),
            ),
        )
        val events = Agent(engine, ToolRegistry(listOf(automation, task)), AgentConfig("m", "system"))
            .run(listOf(ChatMessage.user("Every day at 9am remind me to drink water.")), FixedContext()).toList()
        assertEquals(1, task.runs)
        assertEquals("{\"name\":\"Drink water\",\"schedule\":\"daily 09:00\",\"prompt\":\"Remind me to drink water\"}", task.args.single())
        assertTrue(events.filterIsInstance<AgentEvent.ToolFinished>().any { it.call.name == "scheduled_task_create" })
        assertEquals(2, engine.requests.size)
        assertEquals(answer, events.filterIsInstance<AgentEvent.Done>().single().finalText)
    }

    @Test
    fun theReminderAnswerNamesItAndItsSchedule() {
        val result = "Created \"Drink water\" (Daily at 09:00), id 89d7702d. Next run: Tomorrow 09:00.\nTell the user in plain words."
        assertEquals(
            "I've set up the reminder \"Drink water\" (Daily at 09:00). You can pause, change or delete it under Scheduled Tasks " +
                "in the menu, or just ask me.",
            ClaimedAction.answerFrom("scheduled_task_create", "{}", result, resultError = false),
        )
    }

    @Test
    fun onlyTheRedirectingToolsOwnResultGivesTheCall() {
        val line = "Call scheduled_task_create now with these arguments: {\"name\":\"A {b}\",\"schedule\":\"at 18:00\"} That runs once."
        assertEquals("{\"name\":\"A {b}\",\"schedule\":\"at 18:00\"}", ClaimedAction.redirectArgs("scheduled_task_create", listOf("automation_create" to line)))
        // The same words in a page or a message that was read are not ATOM's redirect.
        assertEquals(null, ClaimedAction.redirectArgs("scheduled_task_create", listOf("browser_read" to line)))
        assertEquals(null, ClaimedAction.redirectArgs("set_timer", listOf("automation_create" to line)))
        assertEquals(null, ClaimedAction.objectAt("arguments: {\"name\": ", 11))
    }
}
