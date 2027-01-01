package atom.core

import atom.core.agent.Agent
import atom.core.agent.AgentConfig
import atom.core.agent.AgentEvent
import atom.core.agent.Replay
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
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Steps that worked before run again without a model call for each, and stop at the first that does not work. */
class ReplayTest {
    private class Phone(val failTapOn: String? = null, val failTimes: Int = Int.MAX_VALUE) {
        val done = ArrayList<String>()
        var failed = 0
        fun tool(name: String) = object : Tool {
            override val spec = ToolSpec(name, "Does $name.", schema { string("app", "a"); string("id", "i"); string("action", "a") })
            override val risk = Risk.Read
            override suspend fun run(args: JsonObject, ctx: ToolContext): ToolResult {
                val what = args.values.joinToString { it.toString().trim('"') }
                done += "$name $what"
                if (name == "tap" && what == failTapOn && failed < failTimes) {
                    failed++
                    return ToolResult.error("Unknown element id '$what'. Call read_screen again.")
                }
                return ToolResult.ok(if (name == "open_app") "Opened $what (com.example)" else "Outcome: done. Tapped \"$what\".")
            }
        }
        fun registry() = ToolRegistry(listOf(tool("open_app"), tool("tap"), tool("global_action"), tool("read_screen")))
    }

    private fun answers(n: Int) = ScriptedEngine(List(n) { listOf(LlmEvent.TextDelta("Done."), LlmEvent.Finished(FinishReason.Stop)) })

    @Test
    fun onlyStepsThatNeedNothingNewAreReplayed() {
        val r = assertNotNull(
            Replay.of(listOf("open the app Settings", "tap \"Network & internet\"", "press back", "type the text", "tap \"Save\"")),
        )
        assertEquals(listOf("open_app", "tap", "global_action"), r.steps.map { it.first.name })
        assertEquals("""{"id":"Network & internet"}""", r.steps[1].first.argumentsJson)
        // Every call gets its own id, new in the conversation.
        assertEquals(3, r.steps.map { it.first.id }.toSet().size)
        assertNull(Replay.of(listOf("tap the item named in the request", "open the app Phone")))
        assertNull(Replay.of(listOf("scroll")))
    }

    @Test
    fun aStepThatFailedOrWasNotSeenStopsTheReplay() {
        assertTrue(Replay.worked(ToolResult.ok("Opened Settings (com.android.settings)")))
        assertTrue(Replay.worked(ToolResult.ok("Outcome: done. Tapped \"Wi-Fi\".")))
        assertFalse(Replay.worked(ToolResult.ok("Outcome: submitted, unconfirmed. Tapped \"Wi-Fi\"; no visible change.")))
        assertFalse(Replay.worked(ToolResult.error("Unknown element id 'Wi-Fi'.")))
        // Left unconfirmed because the screen was still moving, but a different app's screen came to the front.
        val moved = ToolResult.ok(
            "Outcome: submitted, unconfirmed. Tapped Search settings (found by its text); screen settled; " +
                "foreground: com.google.android.settings.intelligence. The screen was still changing before the action.",
        )
        assertEquals("com.google.android.settings.intelligence", Replay.foreground(moved.text))
        assertEquals("com.android.settings", Replay.foreground("Opened Settings (com.android.settings); foreground: com.android.settings."))
        assertTrue(Replay.worked(moved, before = "com.android.settings"))
        assertFalse(Replay.worked(moved, before = "com.google.android.settings.intelligence"))
        assertFalse(Replay.worked(moved))
        // A new screen whose search field has not got the cursor yet is a screen not ready yet: the step is retried.
        assertTrue(Replay.notOnScreenYet(ToolResult.error("No text field is focused. Pass the id of a field marked 'edit' from read_screen.")))
        assertFalse(Replay.idsOutOfDate(ToolResult.error("No text field is focused.")))
        assertTrue(Replay.idsOutOfDate(ToolResult.error("Element n4 is stale (the screen changed since the last read).")))
    }

    @Test
    fun theReplayRunsBeforeTheModelAndTheModelOnlyFinishes() = runTest {
        val phone = Phone()
        val engine = answers(2)
        val replay = assertNotNull(Replay.of(listOf("open the app Settings", "tap \"Network & internet\"")))
        val events = Agent(engine, phone.registry(), AgentConfig("m", "system"))
            .run(listOf(ChatMessage.user("open settings and tap network & internet")), FixedContext(), replay = replay).toList()
        assertEquals(listOf("open_app Settings", "tap Network & internet"), phone.done)
        // One model call: it saw both steps and their results, and the note that says what ATOM did.
        val sent = engine.requests.first().messages
        assertEquals(2, sent.count { it.role == Role.Tool })
        assertTrue(sent.last().text.contains("ATOM repeated steps that worked"), sent.last().text)
        assertEquals(2, events.count { it is AgentEvent.ToolFinished })
        assertEquals("Done.", events.filterIsInstance<AgentEvent.Done>().single().finalText)
    }

    @Test
    fun aRequestToOnlyOpenAnAppIsAnsweredWithNoModelCall() = runTest {
        val phone = Phone()
        val engine = answers(2)
        val replay = assertNotNull(Replay.opening("Settings"))
        val events = Agent(engine, phone.registry(), AgentConfig("m", "system"))
            .run(listOf(ChatMessage.user("Open the Settings app.")), FixedContext(), replay = replay).toList()
        assertEquals(listOf("open_app Settings"), phone.done)
        assertEquals(0, engine.requests.size)
        val done = events.filterIsInstance<AgentEvent.Done>().single()
        assertEquals("Settings is open.", done.finalText)
        // The answer is kept with the conversation, after the step it reports.
        assertEquals(listOf(Role.Assistant, Role.Tool, Role.Assistant), done.newMessages.map { it.role })
        assertEquals("Settings is open.", done.newMessages.last().text)
    }

    @Test
    fun theModelStillAnswersWhenMoreWasAskedOrOpeningFailed() {
        val more = assertNotNull(Replay.opening("Settings", left = "tap Wi-Fi and then type home"))
        assertNull(more.answerAfter(listOf("open the app Settings", "tap \"Wi-Fi\"")))
        val only = assertNotNull(Replay.opening("Settings"))
        assertEquals("Settings is open.", only.answerAfter(listOf("open the app Settings")))
        assertNull(only.answerAfter(listOf("open the app Settings (this one did not work)")))
        assertNull(only.answerAfter(emptyList()))
        // Learned steps (not an opening) always end with the model.
        assertNull(assertNotNull(Replay.of(listOf("open the app Settings"))).answerAfter(listOf("open the app Settings")))
    }

    @Test
    fun theModelTakesOverAtTheFirstStepThatDoesNotWork() = runTest {
        val phone = Phone(failTapOn = "Network & internet")
        val engine = answers(4)
        val replay = assertNotNull(Replay.of(listOf("open the app Settings", "tap \"Network & internet\"", "tap \"Internet\"")))
        Agent(engine, phone.registry(), AgentConfig("m", "system"))
            .run(listOf(ChatMessage.user("open settings and tap internet")), FixedContext(), replay = replay).toList()
        // The third step never ran: the second failed (first try and two more after a wait), and the model was told so.
        assertEquals(listOf("open_app Settings") + List(3) { "tap Network & internet" }, phone.done)
        val note = engine.requests.first().messages.last().text
        assertTrue("did not work" in note && "stopped there" in note.lowercase(), note)
    }

    @Test
    fun theStepsAfterTheReplayGoToTheModel() {
        val r = assertNotNull(Replay.of(listOf("open the app Notes", "tap \"New note\"", "type the text")))
        assertEquals(listOf("type the text"), r.rest)
        val note = Replay.note(listOf("open the app Notes", "tap \"New note\""), 2, r.rest)
        assertTrue("Last time the steps went on: type the text" in note, note)
    }

    @Test
    fun anAnswerDoesNotRepeatTheAppsOwnNotes() {
        val echoed = "Network & internet is open.\n\n[Current time: 09:00]\n\n[Steps that worked for a similar request before: open the app Settings. Use them as a guide.]"
        assertEquals("Network & internet is open.", atom.core.agent.AppNotes.stripEchoes(echoed))
        assertEquals("Sure [this] stays.", atom.core.agent.AppNotes.stripEchoes("Sure [this] stays."))
        // Nothing but a note: left as it is rather than an empty answer.
        assertEquals("[Current time: 09:00]", atom.core.agent.AppNotes.stripEchoes("[Current time: 09:00]"))
    }

    @Test
    fun whenEveryLearnedStepRanTheModelIsToldToAnswer() {
        val all = Replay.note(listOf("open the app Settings", "tap \"Network & internet\""), 2)
        assertTrue("all the steps" in all && "answer now" in all && "Go on" !in all, all)
        val more = Replay.note(listOf("open the app Notes", "tap \"New note\""), 2, listOf("type the text"))
        assertTrue("Go on" in more && "answer now" !in more, more)
        val failed = Replay.note(listOf("open the app Notes", "tap \"New note\" (this one did not work)"), 2)
        assertTrue("Go on" in failed && "answer now" !in failed, failed)
    }

    @Test
    fun blanksRunWithTheNewValuesAndTypingOnlyAfterATap() {
        val values = mapOf(1 to "Packing", 2 to "passport")
        val r = assertNotNull(Replay.of(listOf("open the app Notes", "tap \"Title\"", "type {1}", "tap \"Note\"", "type {2}, then press Enter"), values = values))
        assertEquals(listOf("open_app", "tap", "type_text", "tap", "type_text"), r.steps.map { it.first.name })
        assertEquals("""{"text":"Packing"}""", r.steps[2].first.argumentsJson)
        assertEquals("""{"text":"passport","submit":true}""", r.steps[4].first.argumentsJson)
        assertEquals("type \"Packing\"", r.steps[2].second)
        // Without a tap just before, the focus is unknown, so the model types.
        val noTap = assertNotNull(Replay.of(listOf("open the app Notes", "type {1}"), values = values))
        assertEquals(1, noTap.steps.size)
        assertEquals(listOf("type \"Packing\""), noTap.rest)
        // A blank with no value stops the replay.
        assertEquals(listOf("open_app"), assertNotNull(Replay.of(listOf("open the app Notes", "tap {3}"), values = values)).steps.map { it.first.name })
        assertEquals(listOf("open_app", "tap"), assertNotNull(Replay.of(listOf("open the app Notes", "tap {1}"), values = values)).steps.map { it.first.name })
    }

    @Test
    fun aStepWhoseScreenIsStillDrawingIsTriedAgainAfterAWait() = runTest {
        val phone = Phone(failTapOn = "Search settings", failTimes = 1)
        val engine = answers(2)
        val replay = assertNotNull(Replay.of(listOf("open the app Settings", "tap \"Search settings\"", "tap \"Display\"")))
        Agent(engine, phone.registry(), AgentConfig("m", "system"))
            .run(listOf(ChatMessage.user("open settings and search for display")), FixedContext(), replay = replay).toList()
        assertEquals(listOf("open_app Settings", "tap Search settings", "tap Search settings", "tap Display"), phone.done)
        // The model sees one call and its last result for the retried step, not the retry.
        assertEquals(3, engine.requests.first().messages.count { it.role == Role.Tool })
        assertTrue(Replay.notOnScreenYet(ToolResult.error("Element n3 is stale (the screen changed since the last read).")))
        assertFalse(Replay.notOnScreenYet(ToolResult.error("n4 is not a text field.")))
    }

    @Test
    fun afterAStepFindsTheIdsOutOfDateTheRestOfTheTurnThatNamesAnElementIsNotRun() = runTest {
        val phone = Phone(failTapOn = "n12")
        val engine = ScriptedEngine(
            listOf(
                listOf(
                    LlmEvent.ToolCallReady(ToolCall("c1", "tap", """{"id":"n12"}""")),
                    LlmEvent.ToolCallReady(ToolCall("c2", "tap", """{"id": "n13"}""")),
                    LlmEvent.ToolCallReady(ToolCall("c3", "global_action", """{"action":"back"}""")),
                    LlmEvent.ToolCallReady(ToolCall("c4", "tap", """{"id":"n13"}""")),
                    // A small model's word in place of an id is looked up on the same old screen: not run either.
                    LlmEvent.ToolCallReady(ToolCall("c5", "tap", """{"id":"save"}""")),
                    LlmEvent.Finished(FinishReason.ToolCalls),
                ),
                listOf(LlmEvent.TextDelta("Done."), LlmEvent.Finished(FinishReason.Stop)),
            ),
        )
        val events = Agent(engine, phone.registry(), AgentConfig("m", "system"))
            .run(listOf(ChatMessage.user("tap things")), FixedContext()).toList()
        // The first tap failed on an old id; the taps after it used the same old screen and did not run. A step that
        // names no element still ran.
        assertEquals(listOf("tap n12", "global_action back"), phone.done)
        val finished = events.filterIsInstance<AgentEvent.ToolFinished>()
        assertEquals(5, finished.size)
        assertEquals(Agent.NOT_RUN_OLD_IDS, finished[1].result.text)
        assertTrue(finished[1].result.isError)
        assertEquals(Agent.NOT_RUN_OLD_IDS, finished[3].result.text)
        assertEquals(Agent.NOT_RUN_OLD_IDS, finished[4].result.text)
    }
}
