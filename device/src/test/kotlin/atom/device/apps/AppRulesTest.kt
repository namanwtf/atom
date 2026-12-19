package atom.device.apps

import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class AppRulesTest {
    private val bank = AppRules.Entry("com.example.bank", "My Bank", AppRules.Rule.Never)
    private val chat = AppRules.Entry("com.example.chat", "Chatter", AppRules.Rule.Ask)

    @Test
    fun savesAndReadsRules() {
        val raw = AppRules.encode(listOf(bank, chat))
        assertEquals(listOf(bank, chat), AppRules.decode(raw))
        assertEquals(emptyList(), AppRules.decode(null))
        assertEquals(emptyList(), AppRules.decode("broken\nx\tmaybe\tX"))
    }

    @Test
    fun labelWithTabsStaysOneRule() {
        val odd = AppRules.Entry("a.b", "Tab\tName\nTwo", AppRules.Rule.Ask)
        assertEquals(listOf(odd.copy(label = "Tab Name Two")), AppRules.decode(AppRules.encode(listOf(odd))))
    }

    @Test
    fun findsTheAppACallNames() {
        val rules = listOf(bank, chat)
        assertEquals(bank, AppRules.named(buildJsonObject { put("app", JsonPrimitive("my bank")) }, rules))
        assertEquals(bank, AppRules.named(buildJsonObject { put("app", JsonPrimitive("com.example.bank")) }, rules))
        assertEquals(chat, AppRules.named(buildJsonObject { put("package", JsonPrimitive("Chatter")) }, rules))
        assertNull(AppRules.named(buildJsonObject { put("app", JsonPrimitive("Maps")) }, rules))
        assertNull(AppRules.named(buildJsonObject { put("text", JsonPrimitive("My Bank")) }, rules))
    }
}
