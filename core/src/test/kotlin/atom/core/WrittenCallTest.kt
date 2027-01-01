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

    @Test
    fun anAnswerThatIsOnlyAJsonCallIsSeenForAnyTool() {
        // The phone test zh: asked to reply with one word, the model answered with this.
        val zh = "{\n  \"name\": \"global_action\",\n  \"arguments\": {\n    \"action\": \"notifications_current\"\n  }\n}"
        val all = names + "global_action"
        assertEquals("global_action", ToolSyntax.onlyCall(zh, all))
        assertEquals("global_action", ToolSyntax.onlyCall("```json\n$zh\n```", all))
        // Words around it, an unknown name, or plain text: not this check.
        assertEquals(null, ToolSyntax.onlyCall("QUEUED", all))
        assertEquals(null, ToolSyntax.onlyCall("Here is the result: $zh", all))
        assertEquals(null, ToolSyntax.onlyCall("{\"name\": \"Priya\", \"age\": 30}", all))
    }

    @Test
    fun anOnlyJsonAnswerGoesBackOnceThenThePlainAnswerStands() = runTest {
        // A screen tool, which the written-command check leaves alone: only the whole-answer check sees it.
        val screen = object : Tool {
            override val spec = ToolSpec("global_action", "Back, home, the shade.", schema { string("action", "a") })
            override val risk = Risk.Act
            override val usesPhoneUi = true
            override suspend fun run(args: JsonObject, ctx: ToolContext) = ToolResult.ok("done")
        }
        val json = "{\"name\": \"global_action\", \"arguments\": {\"action\": \"notifications_current\"}}"
        val engine = ScriptedEngine(listOf(say(json), say("QUEUED")))
        val events = Agent(engine, ToolRegistry(listOf(screen)), AgentConfig("m", "system"))
            .run(listOf(ChatMessage.user("Now reply with just the word QUEUED.")), FixedContext()).toList()
        assertEquals(2, engine.requests.size)
        assertTrue(engine.requests[1].messages.last().text.startsWith("Your reply was a call to global_action written as text"))
        assertEquals("QUEUED", events.filterIsInstance<AgentEvent.Done>().single().finalText)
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

/** An answer that says a timer, an alarm, a message or a call is done, with no tool that does it run, goes back once. */
class ClaimedActionTest {
    private val clock = setOf("set_alarm", "set_timer", "alarms_and_timers", "change_alarm")

    @Test
    fun claimsWithNoToolAreSeen() {
        val x = "I have set a 5-minute timer. It will start in 5 minutes. Here is how it looks:\n\n- Timer label: 5-Minute Timer"
        assertEquals("set_timer", atom.core.agent.ClaimedAction.unrun(x, clock, setOf("alarms_and_timers")))
        assertEquals("set_timer", atom.core.agent.ClaimedAction.unrun("A 5-minute timer has been set.", clock, emptySet()))
        assertEquals("set_alarm", atom.core.agent.ClaimedAction.unrun("I've set an alarm for 7:30 AM.", clock, emptySet()))
        assertEquals("send_message", atom.core.agent.ClaimedAction.unrun("I've sent the message to Mom.", setOf("send_message"), emptySet()))
    }

    @Test
    fun aReminderOnlyDescribedIsSentBackToBeMade() {
        // The new app's answer in comparison run 53031175063: a whole plan for the reminder, and no call.
        val plan = "I will schedule a reminder for you to drink water at 9 AM every day using a scheduled task. It will " +
            "notify you once it runs. Here is the task I will create:\n- Name: Morning Water Reminder\nThis task will be " +
            "created and set to run daily at 9:00 AM. If you need any adjustments, feel free to let me know!"
        val sched = setOf("scheduled_task_create", "automation_create", "set_alarm", "set_timer")
        assertEquals("scheduled_task_create", atom.core.agent.ClaimedAction.unrun(plan, sched, emptySet()))
        assertEquals(null, atom.core.agent.ClaimedAction.unrun(plan, sched, setOf("scheduled_task_create")))
        // An alarm that ran is the reminder.
        assertEquals(null, atom.core.agent.ClaimedAction.unrun("Your daily reminder has been set for 9 AM.", sched, setOf("set_alarm")))
        assertEquals(null, atom.core.agent.ClaimedAction.unrun("I will remind you to stay hydrated.", sched, emptySet()))
    }

    @Test
    fun aPromiseWithNoCallIsSentBackUnlessItWaitsForTheUser() {
        assertEquals("set_timer", atom.core.agent.ClaimedAction.unrun("I will set a timer for 5 minutes.", clock, emptySet()))
        assertEquals("send_message", atom.core.agent.ClaimedAction.unrun("I'll send the message to Mom now.", setOf("send_message"), emptySet()))
        assertEquals("phone_call", atom.core.agent.ClaimedAction.unrun("I'll call Mom now.", setOf("phone_call"), emptySet()))
        assertEquals(null, atom.core.agent.ClaimedAction.unrun("I'll send it once you confirm the number.", setOf("send_message"), emptySet()))
        assertEquals(null, atom.core.agent.ClaimedAction.unrun("I'll call you when it's done.", setOf("phone_call"), emptySet()))
        // A claim that it is done still counts when the same sentence offers more help.
        assertEquals(
            "send_message",
            atom.core.agent.ClaimedAction.unrun("I've sent the message to Mom; let me know if you want more.", setOf("send_message"), emptySet()),
        )
    }

    @Test
    fun doneByAToolQuestionsAndFailuresAreLeftAlone() {
        assertEquals(null, atom.core.agent.ClaimedAction.unrun("I have set a 5-minute timer.", clock, setOf("set_timer")))
        assertEquals(null, atom.core.agent.ClaimedAction.unrun("Shall I set a timer for 5 minutes?", clock, emptySet()))
        assertEquals(null, atom.core.agent.ClaimedAction.unrun("I couldn't set the timer: the clock app is missing.", clock, emptySet()))
        assertEquals(null, atom.core.agent.ClaimedAction.unrun("Your next alarm is at 07:30.", clock, emptySet()))
        // Not offered in this run: nothing to call.
        assertEquals(null, atom.core.agent.ClaimedAction.unrun("I've sent the message.", clock, emptySet()))
        assertEquals(null, atom.core.agent.ClaimedAction.unrun("Paris is the capital of France.", clock, emptySet()))
    }
}
