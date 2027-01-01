package atom.desktop.live

import atom.desktop.Screen
import java.awt.Color
import java.awt.image.BufferedImage
import javax.imageio.ImageIO
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SightTest {
    /** A 2560 × 1600 screen with a window whose place [shift] moves. */
    class FakeScreen(var shift: Int = 0, var blank: Boolean = false) : Screen {
        val done = mutableListOf<String>()
        override fun capture(): BufferedImage = BufferedImage(2560, 1600, BufferedImage.TYPE_INT_RGB).also { img ->
            val g = img.createGraphics()
            g.color = Color(0x2B, 0x4C, 0x7E)
            g.fillRect(0, 0, img.width, img.height)
            if (!blank) {
                g.color = Color.WHITE
                g.fillRect(300 + shift, 200, 1400, 900)
                g.color = Color(0x1A, 0x73, 0xE8)
                g.fillRect(400 + shift, 300, 300, 80)
            } else {
                g.color = Color.BLACK
                g.fillRect(0, 0, img.width, img.height)
            }
            g.dispose()
        }
        override fun click(x: Int, y: Int, right: Boolean, double: Boolean) { done += "click $x,$y" }
        override fun type(text: String) { done += "type $text" }
        override fun press(keys: List<Int>) { done += "press $keys" }
        override fun scroll(x: Int, y: Int, notches: Int) { done += "scroll $notches" }
    }

    @Test
    fun picturesAreSmallAndMapBackToTheScreen() {
        val sight = Sight(FakeScreen(), { ScreenReader.None }, { emptyList() })
        val f = sight.look()
        assertEquals(Sight.MAX_WIDTH, f.width)
        assertEquals(800, f.height)
        assertEquals(2.0, f.scale)
        assertEquals(1000 to 600, f.toScreen(500, 300))
        assertEquals(500 to 300, f.toPicture(1000, 600))
        assertTrue(f.jpeg.size < 120_000, "the picture is ${f.jpeg.size} bytes")
        val img = ImageIO.read(f.jpeg.inputStream())
        assertEquals(1280, img.width)
        assertFalse(f.blank)
    }

    @Test
    fun anUnchangedScreenIsNotSentAgain() {
        val screen = FakeScreen()
        val sight = Sight(screen, { ScreenReader.None }, { emptyList() })
        assertTrue(sight.look().changed, "the first look is new")
        assertFalse(sight.look().changed, "nothing moved")
        screen.shift = 400
        assertTrue(sight.look().changed, "the window moved")
        assertFalse(sight.look().changed)
        sight.reset()
        assertTrue(sight.look().changed, "a new request looks afresh")
    }

    @Test
    fun atomsOwnBarIsPaintedOverSoItNeitherChangesNorShows() {
        val screen = FakeScreen()
        var own = emptyList<IntArray>()
        val sight = Sight(screen, { ScreenReader.None }, { own })
        val before = sight.signatureNow()
        own = listOf(intArrayOf(0, 1300, 2560, 300))
        val masked = Sight.mask(screen.capture(), own)
        assertEquals(Color(0x2A, 0x2A, 0x2F).rgb, masked.getRGB(1280, 1450), "ATOM's bar is a flat grey box")
        assertFalse(sight.movedFrom(Sight.signature(masked)))
        assertTrue(before.isNotEmpty())
    }

    @Test
    fun theGridIsDrawnOnlyWhenTheSystemGivesNoControls() {
        val screen = FakeScreen()
        val plain = Sight(screen, { ScreenReader.None }, { emptyList() }).look()
        val reader = object : ScreenReader {
            override val name = "test"
            override fun frontApp() = "Notes"
            override fun controls(max: Int) = listOf(UiElement("button", "New Note", 800, 600, 600, 160, false))
            override fun labelAt(x: Int, y: Int) = "New Note"
            override fun focusedIsSecure() = false
        }
        val withControls = Sight(screen, { reader }, { emptyList() }).look()
        assertEquals("Notes", withControls.app)
        assertEquals(1, withControls.controls.size)
        assertFalse(plain.jpeg.contentEquals(withControls.jpeg), "the grid is only on the picture without controls")
        val img = BufferedImage(400, 300, BufferedImage.TYPE_INT_RGB).also { i ->
            val g = i.createGraphics()
            g.color = Color(0x2B, 0x4C, 0x7E)
            g.fillRect(0, 0, 400, 300)
            g.dispose()
        }
        val before = img.getRGB(100, 150)
        Sight.drawGrid(img)
        assertTrue(img.getRGB(100, 150) != before, "a line runs down x = 100")
        assertEquals(before, img.getRGB(150, 150), "and not between the lines")
    }

    @Test
    fun aHiddenScreenIsToldApart() {
        val f = Sight(FakeScreen(blank = true), { ScreenReader.None }, { emptyList() }).look()
        assertTrue(f.blank)
    }
}
