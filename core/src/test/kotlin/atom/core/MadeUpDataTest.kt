package atom.core

import atom.core.agent.Agent
import atom.core.agent.AgentConfig
import atom.core.agent.AgentEvent
import atom.core.agent.MadeUpData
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

/** An answer with data no tool gave goes back to the model once, to read the phone with a tool. */
class MadeUpDataTest {
    /** What the phone test model answered to "What was my last notification about?" without calling anything. */
    private val madeUp = "I will now check your recent notifications. Please wait while I gather the information.\n\n" +
        "*Fetching notifications...*\n\n*Notifications current:*\n\n" +
        "- [App Name] - Title: \"Notification Title\" - Text: \"This is a notification message.\""

    @Test
    fun placeholdersAndFetchClaimsAreSeen() {
        listOf(
            madeUp,
            "- [App Name] - Title: \"Notification Title\"",
            "Your last message was from [Sender] at 9:00.",
            "Your battery is at [X]% and charging.",
            "This is another notification from your bank.",
            "Fetching your alarms...",
            "*Retrieving messages…*",
            "Please wait while I look that up.",
            "I have checked your notifications: nothing new.",
            "Let me check your battery level.",
            "I've looked through your recent apps and you used Chrome most.",
        ).forEach { assertTrue(MadeUpData.suspect(it), it) }
    }

    @Test
    fun plainChatAndDraftsAreLeftAlone() {
        listOf(
            "Paris is the capital of France.",
            "Your last notification was from Messages: Dinner - Pizza at 8.",
            // A letter or an invite the user asked for keeps its fill-in fields.
            "Dear [Name],\n\nI am writing about the rent for [Month]. Best, [Your Name]",
            "Join us at [Event Name] on [Date] at [Time].",
            "- [x] buy milk\n- [ ] call mum",
            "See [the docs](https://example.com) for details.",
            "I've read your message and here is a better version.",
            "I checked the math: 12 x 4 = 48.",
            "Checking in on you! How was your day?",
            "Loading a page takes a few seconds on slow networks.",
            "Let me know if you need anything else.",
            "",
        ).forEach { assertFalse(MadeUpData.suspect(it), it) }
    }

    @Test
    fun theNoteNamesTheToolForWhatWasAsked() {
        val loaded = MadeUpData.note("What was my last notification about?", setOf("notifications_current", "read_screen"))
        assertTrue("notifications_current" in loaded, loaded)
        assertFalse("enable_tools" in loaded, loaded)
        assertFalse("device_status" in loaded, loaded)
        // Not loaded yet: the group to load comes with it.
        val missing = MadeUpData.note("how much battery do I have?", setOf("read_screen"))
        assertTrue("device_status" in missing && "\"phone\"" in missing, missing)
        assertTrue("alarms_and_timers" in MadeUpData.note("when is my next alarm?", emptySet()))
        assertTrue("app_usage" in MadeUpData.note("which apps did I use today?", emptySet()))
        // Nothing named: the common readers.
        val any = MadeUpData.note("what's up?", emptySet())
        assertTrue("notifications_current" in any && "device_status" in any, any)
    }

    private class Notifications : Tool {
        var runs = 0
        override val spec = ToolSpec("notifications_current", "Current notifications.", schema { string("app", "a") })
        override val risk = Risk.Read
        override suspend fun run(args: JsonObject, ctx: ToolContext): ToolResult {
            runs++
            return ToolResult.ok("Shell: Dinner - Pizza at 8")
        }
    }

    private fun say(text: String) = listOf(LlmEvent.TextDelta(text), LlmEvent.Finished(FinishReason.Stop))

    private val read = listOf(LlmEvent.ToolCallReady(ToolCall("c1", "notifications_current", "{}")), LlmEvent.Finished(FinishReason.ToolCalls))

    @Test
    fun atomReadsThePhoneItselfWhenTheModelMadeItUp() = runTest {
        val tool = Notifications()
        val engine = ScriptedEngine(listOf(say(madeUp), say("Your last notification: Dinner, Pizza at 8.")))
        val events = Agent(engine, ToolRegistry(listOf(tool)), AgentConfig("m", "system"))
            .run(listOf(ChatMessage.user("What was my last notification about?")), FixedContext()).toList()
        assertEquals(1, tool.runs)
        val sent = engine.requests[1].messages
        assertTrue(sent.any { m -> m.toolCalls.any { it.name == "notifications_current" } })
        assertTrue(sent.any { "Pizza at 8" in it.text })
        assertTrue(MadeUpData.readNote("notifications_current") in sent.last().text)
        // The read is a step the user sees; the made-up answer is not.
        assertEquals(1, events.filterIsInstance<AgentEvent.ToolFinished>().count { it.call.name == "notifications_current" })
        val done = events.filterIsInstance<AgentEvent.Done>().single()
        assertEquals("Your last notification: Dinner, Pizza at 8.", done.finalText)
    }

    @Test
    fun withoutAPlainReadTheModelIsToldWhichTool() = runTest {
        // Text messages need a search: the model is told to make it.
        val tool = Notifications()
        val engine = ScriptedEngine(listOf(say("Please wait while I gather your texts.\n\n*Fetching messages...*"), read, say("Nothing new.")))
        Agent(engine, ToolRegistry(listOf(tool)), AgentConfig("m", "system"))
            .run(listOf(ChatMessage.user("read my latest texts")), FixedContext()).toList()
        val note = engine.requests[1].messages.last().text
        assertTrue("sms_search" in note && "Never make data up" in note, note)
        assertEquals(1, tool.runs)
    }

    @Test
    fun theLastNotificationIsTheNewestRealOne() {
        val ask = "What was my last notification about?"
        // The system's keyboard notice is newer, but notifications_current lists it after the heading.
        val result = "3 notifications:\njust now Shell: Dinner — Pizza at 8\nSystem and ongoing notices:\n" +
            "just now Android System: AT Translated Set 2 keyboard configured — Keyboard layout set to English (US)."
        assertEquals("Your last notification (just now): Shell: Dinner — Pizza at 8", MadeUpData.answerFor(ask, "notifications_current", result))
        // Only background notices showing: the newest of them, rather than nothing.
        val onlySystem = "1 notifications:\nSystem and ongoing notices:\n2 min ago Android System: USB debugging connected"
        assertEquals("Your last notification (2 min ago): Android System: USB debugging connected", MadeUpData.answerFor(ask, "notifications_current", onlySystem))
    }

    @Test
    fun aPlainReadIsOnlyForWhatWasAskedAndOffered() {
        assertEquals("notifications_current", MadeUpData.readFor("What was my last notification about?", setOf("notifications_current")))
        assertEquals("device_status", MadeUpData.readFor("how much battery do I have?", setOf("device_status")))
        assertEquals(null, MadeUpData.readFor("What was my last notification about?", setOf("read_screen")))
        assertEquals(null, MadeUpData.readFor("read my latest texts", setOf("sms_search")))
        assertEquals(null, MadeUpData.readFor(null, setOf("notifications_current")))
    }

    @Test
    fun onlyOnce() = runTest {
        val engine = ScriptedEngine(listOf(say(madeUp)))
        val events = Agent(engine, ToolRegistry(listOf(Notifications())), AgentConfig("m", "system"))
            .run(listOf(ChatMessage.user("What was my last notification about?")), FixedContext()).toList()
        // Sent back for made-up data once (a later send-back for quotes not in the read is GroundedQuotes, once too).
        assertEquals(1, engine.requests.count { r -> "Never make data up" in r.messages.last().text })
        assertEquals(1, events.filterIsInstance<AgentEvent.Done>().size)
    }

    @Test
    fun aPlainAnswerEndsTheRun() = runTest {
        val engine = ScriptedEngine(listOf(say("Paris is the capital of France.")))
        val events = Agent(engine, ToolRegistry(listOf(Notifications())), AgentConfig("m", "system"))
            .run(listOf(ChatMessage.user("What is the capital of France?")), FixedContext()).toList()
        assertEquals(1, engine.requests.size)
        assertEquals("Paris is the capital of France.", events.filterIsInstance<AgentEvent.Done>().single().finalText)
    }

    @Test
    fun anAnswerAfterAToolCallIsNotChecked() = runTest {
        // The tool ran: a field it left empty ("[App Name]" from a notification without one) is not made up by the model.
        val engine = ScriptedEngine(listOf(read, say("[App Name]: Dinner, Pizza at 8.")))
        Agent(engine, ToolRegistry(listOf(Notifications())), AgentConfig("m", "system"))
            .run(listOf(ChatMessage.user("What was my last notification about?")), FixedContext()).toList()
        assertEquals(2, engine.requests.size)
    }
}
