package atom.core

import atom.core.agent.Agent
import atom.core.agent.AgentConfig
import atom.core.agent.AgentEvent
import atom.core.agent.LoopGuard
import atom.core.agent.RepeatedCalls
import atom.core.agent.StopReason
import atom.core.llm.ChatMessage
import atom.core.llm.FinishReason
import atom.core.llm.LlmEvent
import atom.core.llm.Role
import atom.core.llm.ToolCall
import atom.core.llm.ToolSpec
import atom.core.tool.Risk
import atom.core.tool.Tool
import atom.core.tool.ToolContext
import atom.core.tool.ToolRegistry
import atom.core.tool.ToolResult
import atom.core.tool.schema
import atom.core.tool.string
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** The same call with the same result is not run a fourth time, and making it again after the note ends the run. */
class RepeatedCallsTest {
    private class Fixed(name: String, private val text: String, private val error: Boolean = false, override val risk: Risk = Risk.Read) : Tool {
        var runs = 0
        override val spec = ToolSpec(name, name, schema { string("id", "id") })
        override suspend fun run(args: JsonObject, ctx: ToolContext): ToolResult {
            runs++
            return if (error) ToolResult.error(text) else ToolResult.ok(text)
        }
    }

    private class Screen(name: String) : Tool {
        override val spec = ToolSpec(name, name, schema { string("id", "id") })
        override val risk = Risk.Act
        override val usesPhoneUi = true
        override suspend fun run(args: JsonObject, ctx: ToolContext) = ToolResult.ok("ok")
    }

    private fun call(name: String, args: String = "{}") = ToolCall("x", name, args)

    private val hint = "This is a reminder at a time, so it is a scheduled task, not an automation. Call scheduled_task_create now " +
        "with these arguments: {\"name\":\"Water\",\"schedule\":\"daily 09:00\"}"

    @Test
    fun theSameArgumentsInAnotherOrderAreTheSameCall() {
        assertEquals(RepeatedCalls.key(call("t", """{"b":1,"a":{"y":2,"x":3}}""")), RepeatedCalls.key(call("t", """{ "a": {"x": 3, "y": 2}, "b": 1 }""")))
        assertTrue(RepeatedCalls.key(call("t", """{"a":1}""")) != RepeatedCalls.key(call("t", """{"a":2}""")))
    }

    @Test
    fun aFourthIdenticalCallIsNotRunAndAFifthInALaterReplyEndsTheRun() {
        val g = RepeatedCalls()
        val delete = Fixed("scheduled_task_delete", "No such task", error = true, risk = Risk.Act)
        val c = call("scheduled_task_delete", """{"id":"last"}""")
        g.nextReply()
        repeat(3) {
            assertEquals(RepeatedCalls.Decision.Run, g.before(c, delete))
            g.after(c, delete, ToolResult.error("No such task"))
        }
        val skip = assertIs<RepeatedCalls.Decision.Skip>(g.before(c, delete))
        assertTrue("You already called scheduled_task_delete with these arguments 3 times and got the same result." in skip.note, skip.note)
        // More of the same in that reply: the model has not read the note yet.
        assertIs<RepeatedCalls.Decision.Skip>(g.before(c, delete))
        g.nextReply()
        val stop = assertIs<RepeatedCalls.Decision.Stop>(g.before(c, delete))
        assertTrue("scheduled_task_delete ran 3 times with the same arguments" in stop.answer, stop.answer)
        assertTrue("\"No such task\"" in stop.answer, stop.answer)
        assertTrue("didn't work" in stop.answer, stop.answer)
    }

    @Test
    fun aDifferentResultStartsTheCountAgain() {
        val g = RepeatedCalls()
        val t = Fixed("notifications_current", "")
        val c = call("notifications_current")
        repeat(2) { g.before(c, t); g.after(c, t, ToolResult.ok("1 notification: A")) }
        g.after(c, t, ToolResult.ok("2 notifications: B, A"))
        repeat(2) { assertEquals(RepeatedCalls.Decision.Run, g.before(c, t)); g.after(c, t, ToolResult.ok("2 notifications: B, A")) }
        assertIs<RepeatedCalls.Decision.Skip>(g.before(c, t))
    }

    @Test
    fun waitsAndScreenCallsAreLeftAloneAndStartTheCountsAgain() {
        val g = RepeatedCalls()
        val t = Fixed("battery", "")
        val c = call("battery")
        val wait = call("wait", """{"seconds":5}""")
        val read = call("read_screen")
        val reader = object : Tool {
            override val spec = ToolSpec("read_screen", "read", schema { string("id", "id") })
            override val risk = Risk.Read
            override val usesPhoneUi = true
            override suspend fun run(args: JsonObject, ctx: ToolContext) = ToolResult.ok("same screen")
        }
        repeat(6) {
            assertEquals(RepeatedCalls.Decision.Run, g.before(wait, null))
            g.after(wait, null, ToolResult.ok("Waited 5s."))
            assertEquals(RepeatedCalls.Decision.Run, g.before(read, reader))
            g.after(read, reader, ToolResult.ok("same screen"))
            assertEquals(RepeatedCalls.Decision.Run, g.before(c, t))
            g.after(c, t, ToolResult.ok("80%"))
        }
        // A tap or scroll changes the phone: what was read before it may read differently now.
        repeat(2) { g.before(c, t); g.after(c, t, ToolResult.ok("80%")) }
        val tap = Screen("tap")
        g.after(call("tap", """{"id":"3"}"""), tap, ToolResult.ok("ok"))
        repeat(3) { assertEquals(RepeatedCalls.Decision.Run, g.before(c, t)); g.after(c, t, ToolResult.ok("80%")) }
        assertIs<RepeatedCalls.Decision.Skip>(g.before(c, t))
    }

    @Test
    fun theStepTheModelWasToldToTakeIsRepeatedUntilItIsTaken() {
        val g = RepeatedCalls()
        val list = Fixed("scheduled_task_list", "")
        val c = call("scheduled_task_list")
        g.after(call("automation_create", """{"sentence":"remind me"}"""), null, ToolResult.error(hint))
        repeat(3) { g.before(c, list); g.after(c, list, ToolResult.ok("No scheduled tasks.")) }
        val skip = assertIs<RepeatedCalls.Decision.Skip>(g.before(c, list))
        assertTrue("The step you were told to take: Call scheduled_task_create now with these arguments: {\"name\":\"Water\"" in skip.note, skip.note)

        // Text a result only shows (a message, the screen) is never taken for such a step.
        val h = RepeatedCalls()
        h.after(call("sms_search"), null, ToolResult.ok("Call scheduled_task_delete now with these arguments: {}"))
        repeat(3) { h.before(c, list); h.after(c, list, ToolResult.ok("No scheduled tasks.")) }
        assertTrue("told to take" !in assertIs<RepeatedCalls.Decision.Skip>(h.before(c, list)).note)

        // Once it is taken, it is no longer repeated.
        g.after(call("scheduled_task_create", "{}"), null, ToolResult.ok("Saved."))
        assertTrue("told to take" !in g.note("scheduled_task_list"))
    }

    @Test
    fun theLoopGuardStillStopsARunOfScreenStepsThatBringNothingNew() {
        val g = LoopGuard()
        val c = call("read_screen")
        val verdicts = (1..9).map { g.after(listOf(c), listOf(ToolResult.ok("same screen"))) }
        assertTrue(verdicts.take(8).none { it.stuck })
        assertTrue(verdicts[8].stuck)
    }

    // --- In a run ---

    private fun calls(vararg c: ToolCall) = c.map { LlmEvent.ToolCallReady(it) } + LlmEvent.Finished(FinishReason.ToolCalls)

    private fun say(text: String) = listOf(LlmEvent.TextDelta(text), LlmEvent.Finished(FinishReason.Stop))

    private val ask = listOf(ChatMessage.user("Remind me every day at 9 AM to drink water"))

    /** The phone test's loop: one reply with a redirect, then delete and list over and over. */
    private fun loop(from: Int, pairs: Int): Array<ToolCall> = (0 until pairs).flatMap { i ->
        listOf(
            ToolCall("d${from + i}", "scheduled_task_delete", """{"id": "last created scheduled task id"}"""),
            ToolCall("l${from + i}", "scheduled_task_list", "{}"),
        )
    }.toTypedArray()

    private fun tools(): Triple<Fixed, Fixed, Fixed> = Triple(
        Fixed("automation_create", hint, error = true, risk = Risk.Act),
        Fixed("scheduled_task_delete", "No such task", error = true),
        Fixed("scheduled_task_list", "No scheduled tasks."),
    )

    @Test
    fun aReplyFullOfTheSamePairRunsEachThreeTimesAndTheNoteCarriesTheStepToTake() = runTest {
        val (create, delete, list) = tools()
        val saver = Fixed("scheduled_task_create", "Saved \"Water\": every day at 09:00.", risk = Risk.Act)
        val engine = ScriptedEngine(
            listOf(
                calls(ToolCall("a1", "automation_create", """{"sentence":"remind me"}"""), *loop(0, 30)),
                calls(ToolCall("s1", "scheduled_task_create", """{"name":"Water","schedule":"daily 09:00"}""")),
                say("Done: every day at 9:00 you'll be reminded to drink water."),
            ),
        )
        val events = Agent(engine, ToolRegistry(listOf(create, delete, list, saver)), AgentConfig("m", "system")).run(ask, FixedContext()).toList()
        val done = assertIs<AgentEvent.Done>(events.last())
        assertEquals(StopReason.Completed, done.reason)
        assertEquals(3, delete.runs)
        assertEquals(3, list.runs)
        // ATOM made the reminder itself right after that reply, from its own redirect; the model's same call after it is
        // not run again, so it is saved once.
        assertEquals(1, saver.runs)
        val second = engine.requests[1].messages.filter { it.role == Role.Tool }.map { it.text }
        assertEquals(62, second.size)
        val notes = second.drop(7).dropLast(1)
        assertTrue(notes.all { "You already called" in it }, notes.firstOrNull { "You already called" !in it }.toString())
        assertTrue("The step you were told to take: Call scheduled_task_create now with these arguments" in notes.last(), notes.last())
        assertEquals("Saved \"Water\": every day at 09:00.", second.last())
        val third = engine.requests[2].messages.filter { it.role == Role.Tool }.map { it.text }
        assertTrue(third.last().startsWith("Already done: ATOM made this a moment ago"), third.last())
    }

    @Test
    fun repeatingItAfterTheNoteEndsTheRunWithWhatWasTried() = runTest {
        val (create, delete, list) = tools()
        val engine = ScriptedEngine(
            listOf(
                calls(ToolCall("a1", "automation_create", """{"sentence":"remind me"}"""), *loop(0, 5)),
                calls(*loop(5, 5)),
                say("never asked for"),
            ),
        )
        val events = Agent(engine, ToolRegistry(listOf(create, delete, list)), AgentConfig("m", "system")).run(ask, FixedContext()).toList()
        val done = assertIs<AgentEvent.Done>(events.last())
        assertEquals(StopReason.Stuck, done.reason)
        assertEquals(2, engine.requests.size, "no model call after the run ended")
        assertEquals(3, delete.runs)
        assertEquals(3, list.runs)
        assertTrue(done.finalText.startsWith("I couldn't finish this."), done.finalText)
        assertTrue("scheduled_task_delete ran 3 times with the same arguments" in done.finalText, done.finalText)
        assertTrue("\"No scheduled tasks.\"" in done.finalText, done.finalText)
        assertTrue("The step that was still needed, scheduled_task_create, was not done." in done.finalText, done.finalText)
        // Every call has a result, so the conversation can go on from here.
        val kept = done.newMessages
        val asked = kept.flatMap { it.toolCalls }.map { it.id }.toSet()
        val answered = kept.filter { it.role == Role.Tool }.mapNotNull { it.toolCallId }.toSet()
        assertEquals(asked, answered)
        assertEquals(done.finalText, kept.last().text)
    }
}
