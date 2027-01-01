package atom.linux.ui

import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import atom.linux.R

/**
 * JetBrains Mono (SIL Open Font License 1.1, licenses/OFL-1.1.txt), Regular and Bold, bundled as font resources
 * of this module. Only the terminal grid uses it: full-screen programs draw boxes and bars with line-drawing
 * and block letters, which JetBrains Mono has and ATOM's code font (Roboto Mono, atom.ui.theme.BrandFonts.Mono,
 * used for code and command output everywhere else) does not.
 */
object MonoFont {
    val JetBrainsMono: FontFamily = FontFamily(
        Font(R.font.jetbrains_mono_regular, FontWeight.Normal),
        Font(R.font.jetbrains_mono_bold, FontWeight.Bold),
    )
}
