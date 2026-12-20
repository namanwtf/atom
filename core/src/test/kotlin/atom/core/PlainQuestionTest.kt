package atom.core

import atom.core.agent.PlainQuestion
import atom.core.llm.ToolSpec
import atom.core.tool.PerCallRisk
import atom.core.tool.Risk
import atom.core.tool.Tool
import atom.core.tool.ToolContext
import atom.core.tool.ToolResult
import atom.core.tool.schema
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** A question to answer in words keeps the phone as it is: the screen tools refuse and say to answer. */
class PlainQuestionTest {
    @Test
    fun aQuestionInWordsIsPlain() {
        assertTrue(PlainQuestion.matches("What is 2 plus 2?"))
        assertTrue(PlainQuestion.matches("who wrote Hamlet"))
        assertTrue(PlainQuestion.matches("Why is the sky blue?"))
        assertTrue(PlainQuestion.matches("How far is the Moon from the Earth?"))
        assertTrue(PlainQuestion.matches("Can you explain gravity simply?"))
        assertTrue(PlainQuestion.matches("What’s the capital of France?"))
    }

    @Test
    fun anythingAboutThePhoneIsNot() {
        assertFalse(PlainQuestion.matches("What is on my screen?"))
        assertFalse(PlainQuestion.matches("What is this?"))
        assertFalse(PlainQuestion.matches("Is Wi-Fi on?"))
        assertFalse(PlainQuestion.matches("How do I turn on dark mode?"))
        assertFalse(PlainQuestion.matches("Can you open Settings?"))
        assertFalse(PlainQuestion.matches("What time is my alarm?"))
        assertFalse(PlainQuestion.matches("What does https://example.com say?"))
        assertFalse(PlainQuestion.matches("Who called me today?"))
        assertFalse(PlainQuestion.matches("Text mom that I'm late"))
        assertFalse(PlainQuestion.matches("Open YouTube"))
        assertFalse(PlainQuestion.matches(""))
    }

    @Test
    fun routedGroupsMeanATask() {
        assertFalse(PlainQuestion.matches("What is the weather tomorrow?", routedGroups = listOf("browser")))
        assertTrue(PlainQuestion.matches("What is the weather tomorrow?", routedGroups = emptyList()))
    }

    @Test
    fun aLongRequestIsNotPlain() {
        assertFalse(PlainQuestion.matches("What is " + "very ".repeat(25) + "big?"))
    }

    @Test
    fun screenToolsRefuseButReadingStays() = runTest {
        val tap = Fake("tap", phone = true)
        val read = Fake("read_screen", phone = true)
        val search = Fake("web_search", phone = false)
        val shell = FakePerCall("type_text")
        val guarded = PlainQuestion.guard(listOf(tap, read, search, shell)).associateBy { it.spec.name }

        assertSame(read, guarded["read_screen"])
        assertSame(search, guarded["web_search"])
        assertEquals(tap.spec, guarded.getValue("tap").spec)

        val refused = guarded.getValue("tap").run(JsonObject(emptyMap()), ctx)
        assertTrue(refused.isError)
        assertEquals(PlainQuestion.REFUSAL, refused.text)
        assertEquals(0, tap.runs)
        assertFalse(guarded.getValue("tap").usesPhoneUi)
        assertFalse(guarded.getValue("tap").usesPhoneUiFor(JsonObject(emptyMap())))
        assertFalse(guarded.getValue("tap").needsUnlockedScreen)

        assertIs<PerCallRisk>(guarded.getValue("type_text"))
        assertTrue(guarded.getValue("type_text").run(JsonObject(emptyMap()), ctx).isError)
    }

    @Test
    fun aRefusalIsNoFailedPhoneStep() {
        val ledger = atom.core.agent.ActionLedger()
        val tap = PlainQuestion.guard(listOf(Fake("tap", phone = true))).single()
        ledger.record("tap", tap, ToolResult.error(PlainQuestion.REFUSAL))
        assertTrue(ledger.open().isEmpty())
    }

    private open class Fake(name: String, private val phone: Boolean) : Tool {
        var runs = 0
        override val spec = ToolSpec(name, name, schema())
        override val risk = Risk.Act
        override val usesPhoneUi: Boolean get() = phone
        override val needsUnlockedScreen: Boolean get() = phone
        override suspend fun run(args: JsonObject, ctx: ToolContext): ToolResult {
            runs++
            return ToolResult.ok("Outcome: done.")
        }
    }

    private class FakePerCall(name: String) : Fake(name, phone = true), PerCallRisk

    private val ctx = object : ToolContext {
        override val taskId = "plain"
        override suspend fun confirm(action: String) = true
    }
}
