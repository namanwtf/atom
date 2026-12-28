package atom.app.linked

import atom.core.llm.ToolSpec
import atom.core.tool.Risk
import atom.core.tool.Tool
import atom.core.tool.ToolContext
import atom.core.tool.ToolResult
import kotlinx.serialization.json.JsonObject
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
}
