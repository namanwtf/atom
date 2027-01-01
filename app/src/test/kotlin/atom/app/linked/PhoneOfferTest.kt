package atom.app.linked

import atom.core.llm.ToolSpec
import atom.core.tool.Risk
import atom.core.tool.Tool
import atom.core.tool.ToolContext
import atom.core.tool.ToolResult
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class PhoneOfferTest {
    private class T(name: String, override val usesPhoneUi: Boolean = false) : Tool {
        override val spec = ToolSpec(name, name, JsonObject(emptyMap()))
        override val risk = Risk.Read
        override suspend fun run(args: JsonObject, ctx: ToolContext) = ToolResult.ok(name())
        private fun name() = spec.name
    }

    private val all = listOf(
        T("notifications_current"), T("notification_history"), T("set_volume"), T("sms_search"), T("contacts_search"),
        T("send_message", usesPhoneUi = true), T("tap"), T("shell"), T(PhoneTaskTool.NAME, usesPhoneUi = true),
        T("memory_read"), T("memory_append"), T("memory_update"), T("memory_clear"), T("engram_search"), T("engram_remember"),
    )

    private fun names(allowed: Set<String>) = PhoneOffer.select(all, allowed).map { it.spec.name }.toSet()

    @Test
    fun byDefaultOnlyNotificationsAndSimpleSettings() {
        assertEquals(setOf("notifications", "settings"), PhoneOffer.DEFAULT_ON)
        assertEquals(setOf("notifications_current", "notification_history", "set_volume"), names(PhoneOffer.DEFAULT_ON))
    }

    @Test
    fun screenToolsAreNeverOfferedOneByOne() {
        val every = PhoneOffer.Group.entries.map { it.id }.toSet()
        val offered = names(every)
        assertFalse("send_message" in offered)
        assertFalse("tap" in offered)
        assertFalse("shell" in offered)
        // Texting and calling go through a whole phone task instead.
        assertTrue(PhoneTaskTool.NAME in offered)
        assertTrue("sms_search" in offered)
    }

    @Test
    fun nothingWhenEverythingIsOff() {
        assertTrue(names(emptySet()).isEmpty())
    }

    @Test
    fun pairingAgainReplacesTheSameComputer() {
        val a = Computer("Desk", "aa", "192.168.1.2", 4711, 1)
        val moved = a.copy(host = "192.168.1.9", pairedAt = 2)
        val s = LinkedState().with(a).with(moved)
        assertEquals(listOf(moved), s.computers)
        assertTrue(s.on)
        assertTrue(s.without("aa").computers.isEmpty())
        assertEquals(PhoneOffer.DEFAULT_ON + "tasks", s.allowing("tasks", true).allowed)
    }

    @Test
    fun memoryIsOffOnlyUntilSwitchedOnAndNeverRewrittenOrCleared() {
        assertFalse("memory" in PhoneOffer.DEFAULT_ON)
        assertFalse("memory_read" in names(PhoneOffer.DEFAULT_ON))
        assertFalse(PhoneOffer.FORGET in names(PhoneOffer.DEFAULT_ON))
        val offered = names(setOf("memory"))
        // memory_update and memory_clear themselves never go out; forgetting one line does.
        assertEquals(setOf("memory_read", "memory_append", "engram_search", "engram_remember", PhoneOffer.FORGET), offered)
    }

    @Test
    fun forgettingFromTheComputerAsksFirstAndOnlyTakesOneLineOut() = runBlocking {
        val edits = mutableListOf<JsonObject>()
        val update = object : Tool {
            override val spec = ToolSpec("memory_update", "update", JsonObject(emptyMap()))
            override val risk = Risk.Act
            override suspend fun run(args: JsonObject, ctx: ToolContext): ToolResult {
                edits += args
                // Only the last line of the file: it has no line break after it.
                val old = (args["old_text"] as kotlinx.serialization.json.JsonPrimitive).content
                return if (old.endsWith("\n")) ToolResult("not found", isError = true) else ToolResult("Memory updated.")
            }
        }
        val forget = PhoneOffer.select(all.filter { it.spec.name != "memory_update" } + update, setOf("memory")).first { it.spec.name == PhoneOffer.FORGET }
        val args = buildJsonObject { put("text", "- Prefers window seats") }
        assertEquals(Risk.Sensitive, forget.riskFor(args))
        assertEquals("Forget from the phone's memory: \"- Prefers window seats\"", forget.approvalText(args))
        val ctx = object : ToolContext {
            override val taskId = "t"
            override suspend fun confirm(action: String) = true
        }
        val r = forget.run(args, ctx)
        assertFalse(r.isError)
        assertEquals("Forgotten.", r.text)
        assertEquals(listOf("- Prefers window seats\n", "- Prefers window seats"), edits.map { (it["old_text"] as kotlinx.serialization.json.JsonPrimitive).content })
        assertTrue(edits.all { (it["new_text"] as kotlinx.serialization.json.JsonPrimitive).content.isEmpty() })
        // More than one line is never taken.
        assertTrue(forget.run(buildJsonObject { put("text", "a\nb") }, ctx).isError)
        assertEquals(2, edits.size)
    }

    @Test
    fun savingToMemoryFromTheComputerAsksFirstReadingDoesNot() = runBlocking {
        val tools = PhoneOffer.select(all, setOf("memory")).associateBy { it.spec.name }
        val read = tools.getValue("memory_read")
        val append = tools.getValue("memory_append")
        val remember = tools.getValue("engram_remember")
        assertEquals(Risk.Read, read.riskFor(JsonObject(emptyMap())))
        val text = buildJsonObject { put("text", "- Prefers window seats") }
        assertEquals(Risk.Sensitive, append.riskFor(text))
        assertEquals("Save to the phone's memory: \"- Prefers window seats\"", append.approvalText(text))
        assertEquals(
            "Save to the phone's memory: \"Maya is my sister\"",
            remember.approvalText(buildJsonObject { put("fact", "Maya is my sister") }),
        )
        // The wrapped tool still does the same work once the user says yes.
        val ctx = object : ToolContext {
            override val taskId = "t"
            override suspend fun confirm(action: String) = true
        }
        assertEquals("memory_append", append.run(text, ctx).text)
    }
}
