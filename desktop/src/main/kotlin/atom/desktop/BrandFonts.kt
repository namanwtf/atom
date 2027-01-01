package atom.desktop

import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.platform.Font

/**
 * ATOM's brand type, the phone app's own font files (ui/src/main/res/font, copied into this jar at
 * atom/desktop/fonts with their licence, SIL Open Font License 1.1): Inter for text and controls, Cormorant
 * Garamond for a few large titles, Roboto Mono for code and addresses. Each is one variable font; every weight
 * below is one point on its weight axis. Letters a font lacks (Hindi, Chinese, Arabic, emoji) come from the
 * system's fonts, one by one. A missing file falls back to the system font rather than stopping the window.
 */
internal object BrandFonts {
    val Inter: FontFamily by lazy { variable("inter", 100..900) }
    val Display: FontFamily by lazy { variable("cormorant_garamond", 300..700) }
    val Mono: FontFamily by lazy { variable("roboto_mono", 100..700) }

    private fun variable(name: String, weights: IntRange): FontFamily {
        val bytes = BrandFonts::class.java.getResourceAsStream("/atom/desktop/fonts/$name.ttf")?.use { it.readBytes() }
            ?: return FontFamily.Default
        return FontFamily(
            (weights step 100).map { w ->
                Font("atom-$name-$w", bytes, FontWeight(w), FontStyle.Normal, FontVariation.Settings(FontVariation.weight(w)))
            },
        )
    }
}
