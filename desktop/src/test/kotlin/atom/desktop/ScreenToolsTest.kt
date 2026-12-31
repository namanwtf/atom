package atom.desktop

import atom.core.tool.Risk
import atom.core.tool.ToolContext
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.awt.Color
import java.awt.event.KeyEvent
import java.awt.image.BufferedImage
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ScreenToolsTest {
    /** A 2732 × 1536 screen with one dark square, and a log of what ATOM did to it. */
    private class FakeScreen(private val blank: Boolean = false) : Screen {
        val done = mutableListOf<String>()
        override fun capture() = BufferedImage(2732, 1536, BufferedImage.TYPE_INT_RGB).also { img ->
            val g = img.createGraphics()
            g.color = Color.WHITE
            g.fillRect(0, 0, img.width, img.height)
            if (!blank) {
                g.color = Color.DARK_GRAY
                g.fillRect(400, 400, 300, 300)
            }
            g.dispose()
        }
        override fun click(x: Int, y: Int, right: Boolean, double: Boolean) { done += "click $x,$y${if (right) " right" else ""}${if (double) " double" else ""}" }
        override fun type(text: String) { done += "type $text" }
        override fun press(keys: List<Int>) { done += "keys $keys" }
        override fun scroll(x: Int, y: Int, notches: Int) { done += "scroll $x,$y $notches" }
    }

    private val ctx = object : ToolContext {
        override val taskId = "screen-test"
        override suspend fun confirm(action: String) = true
    }

    private fun ScreenTools.named(name: String) = tools.single { it.spec.name == name }

    @Test
    fun aClickInThePictureLandsAtTheSamePlaceOnTheScreen() = runBlocking {
        val screen = FakeScreen()
        val tools = ScreenTools(screen)
        val look = tools.named("computer_screen").run(buildJsonObject { }, ctx)
        // The picture is made 1366 wide (half of this screen), and says so.
        assertTrue(look.text.contains("1366 × 768"), look.text)
        assertEquals(1, look.images.size)
        assertTrue(look.sensitive)
        tools.named("computer_click").run(buildJsonObject { put("x", 275); put("y", 275) }, ctx)
        tools.named("computer_click").run(buildJsonObject { put("x", 10); put("y", 20); put("right", true); put("double", true) }, ctx)
        tools.named("computer_scroll").run(buildJsonObject { put("x", 100); put("y", 100); put("amount", -3) }, ctx)
        tools.named("computer_type").run(buildJsonObject { put("text", "नमस्ते, hello") }, ctx)
        tools.named("computer_key").run(buildJsonObject { put("keys", "ctrl+s") }, ctx)
        assertEquals(
            listOf("click 550,550", "click 20,40 right double", "scroll 200,200 -3", "type नमस्ते, hello", "keys [${KeyEvent.VK_CONTROL}, ${KeyEvent.VK_S}]"),
            screen.done,
        )
        assertEquals(Risk.Read, tools.named("computer_screen").risk)
        assertTrue(tools.tools.filter { it.spec.name != "computer_screen" }.all { it.risk == Risk.Act })
    }

    @Test
    fun keysAreReadByTheirEverydayNames() {
        assertEquals(listOf(KeyEvent.VK_META, KeyEvent.VK_SPACE), ScreenTools.keyCodes("Cmd+Space"))
        assertEquals(listOf(KeyEvent.VK_ALT, KeyEvent.VK_F4), ScreenTools.keyCodes("alt + f4"))
        assertEquals(listOf(KeyEvent.VK_ESCAPE), ScreenTools.keyCodes("esc"))
        assertEquals(listOf(KeyEvent.VK_ENTER), ScreenTools.keyCodes("Return"))
        assertNull(ScreenTools.keyCodes("ctrl+banana"))
        assertNull(ScreenTools.keyCodes(""))
    }

    @Test
    fun aBlankPictureSaysTheSystemHidesTheScreen() = runBlocking {
        val look = ScreenTools(FakeScreen(blank = true)).named("computer_screen").run(buildJsonObject { }, ctx)
        assertTrue(look.text.contains("blank"), look.text)
        val shown = ScreenTools(FakeScreen()).named("computer_screen").run(buildJsonObject { }, ctx)
        assertFalse(shown.text.contains("blank"), shown.text)
    }

    @Test
    fun thePhoneGetsTheScreenOnlyWhenItIsSwitchedOn() {
        val screen = FakeScreen()
        fun names(s: Sharing) = ComputerTools({ s }, emptyList(), { }, "Desk", screen = { screen }).offered().map { it.spec.name }
        assertFalse(names(Sharing()).contains("computer_screen"))
        assertTrue(names(Sharing(screen = true)).containsAll(listOf("computer_screen", "computer_click", "computer_type", "computer_key", "computer_scroll")))
        // Where there is no screen to use, nothing is offered even when it is switched on.
        assertFalse(ComputerTools({ Sharing(screen = true) }, emptyList(), { }, "Desk", screen = { null }).offered().any { it.spec.name == "computer_screen" })
    }
}
