package atom.desktop

import androidx.compose.ui.text.font.FontFamily
import kotlin.test.Test
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class BrandFontsTest {
    @Test
    fun theFontsAndTheirLicenceShipInsideTheApp() {
        for (name in listOf("inter", "cormorant_garamond", "roboto_mono")) {
            val bytes = assertNotNull(BrandFonts::class.java.getResourceAsStream("/atom/desktop/fonts/$name.ttf"), name).use { it.readBytes() }
            // A TrueType file starts with version 1.0 (00 01 00 00).
            assertTrue(bytes.size > 100_000 && bytes[0] == 0.toByte() && bytes[1] == 1.toByte(), "$name is a TrueType font")
        }
        val licence = assertNotNull(BrandFonts::class.java.getResource("/atom/desktop/fonts/OFL-1.1.txt")).readText()
        assertTrue("SIL OPEN FONT LICENSE Version 1.1" in licence && "Inter Project Authors" in licence)
        assertNotEquals<FontFamily>(FontFamily.Default, BrandFonts.Inter)
        assertNotEquals<FontFamily>(FontFamily.Default, BrandFonts.Display)
        assertNotEquals<FontFamily>(FontFamily.Default, BrandFonts.Mono)
    }
}
