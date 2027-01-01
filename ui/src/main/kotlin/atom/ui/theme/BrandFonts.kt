package atom.ui.theme

import android.icu.util.ULocale
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.remember
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.isSpecified
import androidx.compose.ui.unit.sp
import atom.ui.R
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.theme.TextStyles
import java.util.Locale

/**
 * ATOM's brand type, bundled in this module's res/font (SIL Open Font License 1.1, licenses/OFL-1.1.txt):
 * Inter for text and controls, Cormorant Garamond for a few large display titles, Roboto Mono for code.
 * Each is one variable font file; every weight below is one point on its weight axis.
 *
 * None of them draws Devanagari, Chinese or Arabic. Android fills each letter a font lacks from the system
 * fonts, so Hindi, Chinese and Arabic text (and emoji) still show, in the system's own letters.
 */
object BrandFonts {
    val Inter: FontFamily = variable(R.font.inter, 100..900)
    val Display: FontFamily = variable(R.font.cormorant_garamond, 300..700)
    val Mono: FontFamily = variable(R.font.roboto_mono, 100..700)

    private fun variable(res: Int, weights: IntRange): FontFamily = FontFamily(
        (weights step 100).map { w -> Font(res, FontWeight(w), variationSettings = FontVariation.Settings(FontVariation.weight(w))) },
    )

    /**
     * True when [locale]'s language is written in Latin letters, the only ones Cormorant Garamond has. Elsewhere
     * a display title would be all system letters with a stray serif word, so it keeps the system font instead.
     */
    fun displayFits(locale: Locale): Boolean {
        val script = runCatching { ULocale.addLikelySubtags(ULocale.forLocale(locale)).script }.getOrNull().orEmpty()
        if (script.isNotEmpty()) return script == "Latn"
        return locale.language !in NotLatin
    }

    private val NotLatin = setOf(
        "ar", "fa", "ur", "he", "iw", "hi", "mr", "ne", "bn", "pa", "gu", "ta", "te", "kn", "ml", "si", "th", "lo",
        "my", "km", "zh", "ja", "ko", "ru", "uk", "be", "bg", "sr", "mk", "kk", "ky", "mn", "el", "ka", "hy", "am",
    )
}

/** How much larger Cormorant Garamond is set than the system font it replaces: its small letters are shorter. */
const val DisplayScale = 1.2f

private fun TextUnit.scaled(by: Float): TextUnit = if (isSpecified) this * by else this

/**
 * A large display title. Where the app's language is written in Latin letters: Cormorant Garamond, [scale] times
 * larger than [system] and never lighter than regular. Elsewhere [system] unchanged. Only for big titles.
 */
@Composable
@ReadOnlyComposable
fun displayStyle(system: TextStyle, scale: Float = DisplayScale): TextStyle {
    if (!LocalAtomExtras.current.brandDisplay) return system
    val weight = system.fontWeight ?: FontWeight.Normal
    return system.copy(
        fontFamily = BrandFonts.Display,
        fontSize = system.fontSize.scaled(scale),
        lineHeight = system.lineHeight.scaled(scale),
        fontWeight = if (weight < FontWeight.Normal) FontWeight.Normal else weight,
        letterSpacing = 0.sp,
    )
}

/**
 * Miuix large page titles (and the small title they collapse into) in the display font, for [content] only: a
 * top bar. The Miuix bar draws both titles in the main text style, at the title1 and title3 sizes.
 */
@Composable
fun DisplayTitles(content: @Composable () -> Unit) {
    if (LocalAtomExtras.current.brandDisplay) {
        val s = MiuixTheme.textStyles
        val styles = remember(s.main, s.title1, s.title3) {
            s.copy(
                main = s.main.copy(fontFamily = BrandFonts.Display, letterSpacing = 0.sp),
                title1 = s.title1.copy(fontSize = s.title1.fontSize.scaled(DisplayScale)),
                title3 = s.title3.copy(fontSize = s.title3.fontSize.scaled(DisplayScale)),
            )
        }
        MiuixTheme(textStyles = styles, content = content)
    } else {
        content()
    }
}

/** Every Miuix text style in [family]. */
internal fun TextStyles.inFamily(family: FontFamily): TextStyles = copy(
    main = main.copy(fontFamily = family),
    paragraph = paragraph.copy(fontFamily = family),
    body1 = body1.copy(fontFamily = family),
    body2 = body2.copy(fontFamily = family),
    button = button.copy(fontFamily = family),
    footnote1 = footnote1.copy(fontFamily = family),
    footnote2 = footnote2.copy(fontFamily = family),
    headline1 = headline1.copy(fontFamily = family),
    headline2 = headline2.copy(fontFamily = family),
    subtitle = subtitle.copy(fontFamily = family),
    title1 = title1.copy(fontFamily = family),
    title2 = title2.copy(fontFamily = family),
    title3 = title3.copy(fontFamily = family),
    title4 = title4.copy(fontFamily = family),
)
