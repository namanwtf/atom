package atom.desktop

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.chrisbanes.haze.HazeInput
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.blur.HazeBlurStyle
import dev.chrisbanes.haze.blur.HazeColorEffect
import dev.chrisbanes.haze.blur.hazeBlur
import top.yukonga.miuix.kmp.basic.Button
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.CardDefaults
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.verticalScrollBar
import top.yukonga.miuix.kmp.interfaces.ExperimentalScrollBarApi
import top.yukonga.miuix.kmp.theme.ColorSchemeMode
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.theme.ThemeController
import top.yukonga.miuix.kmp.theme.defaultTextStyles

/*
 * The window's look is the phone app's: Miuix (HyperOS) colours, cards and rows, light or dark with the system, the
 * stock Miuix blue as the accent. On a Mac and on Windows 11 the side bar is the system's frosted glass; inside the
 * window the top bars and the message box blur what scrolls under them.
 */

/** Colours the Miuix scheme has no slot for, and how see-through each layer is over the system's glass. */
@Immutable
internal class Palette(
    val dark: Boolean,
    /** Behind everything: the side bar. Clear over the system's glass. */
    val window: Color,
    /** The main area: opaque, so long text stays easy to read; only the side bar lets the glass through. */
    val page: Color,
    /** The main area, always opaque (under frosted bars). */
    val pageSolid: Color,
    val card: Color,
    /** Tiles, chips and fields inside a card. */
    val raised: Color,
    val text: Color,
    val muted: Color,
    val faint: Color,
    val edge: Color,
    val accent: Color,
    val onAccent: Color,
    /** The accent, faint, behind an accent glyph. */
    val accentSoft: Color,
    val green: Color,
    val greenSoft: Color,
    val amber: Color,
    /** Amber for words (darker on light backgrounds, so it reads). */
    val amberText: Color,
    val warnFill: Color,
    val warnEdge: Color,
    val red: Color,
    /** The selected place in the side bar. */
    val selected: Color,
    val hover: Color,
)

private fun palette(dark: Boolean, glass: Boolean): Palette = if (dark) {
    Palette(
        dark = true,
        window = if (glass) Color.Black.copy(alpha = 0.18f) else Color(0xFF121212),
        page = Color.Black,
        pageSolid = Color.Black,
        card = Color(0xFF242424),
        raised = Color(0xFF2F2F2F),
        text = Color(0xFFF2F2F2),
        muted = Color(0xA6FFFFFF),
        faint = Color(0x73FFFFFF),
        edge = Color(0x1AFFFFFF),
        accent = Color(0xFF277AF7),
        onAccent = Color.White,
        accentSoft = Color(0x33277AF7),
        green = Color(0xFF3FB950),
        greenSoft = Color(0x293FB950),
        amber = Color(0xFFF9AB00),
        amberText = Color(0xFFF9AB00),
        warnFill = Color(0xFF2A2110),
        warnEdge = Color(0x66F9AB00),
        red = Color(0xFFFF6B5E),
        selected = if (glass) Color.White.copy(alpha = 0.12f) else Color(0xFF242424),
        hover = Color.White.copy(alpha = 0.06f),
    )
} else {
    Palette(
        dark = false,
        window = if (glass) Color.White.copy(alpha = 0.10f) else Color(0xFFEDEDF0),
        page = Color(0xFFF7F7F7),
        pageSolid = Color(0xFFF7F7F7),
        card = Color.White,
        raised = Color(0xFFF0F0F0),
        text = Color.Black,
        muted = Color(0x99000000),
        faint = Color(0x73000000),
        edge = Color(0x14000000),
        accent = Color(0xFF3482FF),
        onAccent = Color.White,
        accentSoft = Color(0x1F3482FF),
        green = Color(0xFF22A34A),
        greenSoft = Color(0x1F22A34A),
        amber = Color(0xFFF5A300),
        amberText = Color(0xFFA86400),
        warnFill = Color(0xFFFFF6E3),
        warnEdge = Color(0x66F5A300),
        red = Color(0xFFE94634),
        selected = if (glass) Color.White.copy(alpha = 0.62f) else Color.White,
        hover = Color.Black.copy(alpha = 0.04f),
    )
}

private val LocalPalette = staticCompositionLocalOf { palette(dark = true, glass = false) }

/** The window's colours, read as `Ink.Text` and so on. */
internal object Ink {
    val Dark: Boolean @Composable @ReadOnlyComposable get() = LocalPalette.current.dark
    val Window: Color @Composable @ReadOnlyComposable get() = LocalPalette.current.window
    val Page: Color @Composable @ReadOnlyComposable get() = LocalPalette.current.page
    val PageSolid: Color @Composable @ReadOnlyComposable get() = LocalPalette.current.pageSolid
    val Card: Color @Composable @ReadOnlyComposable get() = LocalPalette.current.card
    val Raised: Color @Composable @ReadOnlyComposable get() = LocalPalette.current.raised
    val Text: Color @Composable @ReadOnlyComposable get() = LocalPalette.current.text
    val Muted: Color @Composable @ReadOnlyComposable get() = LocalPalette.current.muted
    val Faint: Color @Composable @ReadOnlyComposable get() = LocalPalette.current.faint
    val Edge: Color @Composable @ReadOnlyComposable get() = LocalPalette.current.edge
    val Accent: Color @Composable @ReadOnlyComposable get() = LocalPalette.current.accent
    val OnAccent: Color @Composable @ReadOnlyComposable get() = LocalPalette.current.onAccent
    val AccentSoft: Color @Composable @ReadOnlyComposable get() = LocalPalette.current.accentSoft
    val Green: Color @Composable @ReadOnlyComposable get() = LocalPalette.current.green
    val GreenSoft: Color @Composable @ReadOnlyComposable get() = LocalPalette.current.greenSoft
    val Amber: Color @Composable @ReadOnlyComposable get() = LocalPalette.current.amber
    val AmberText: Color @Composable @ReadOnlyComposable get() = LocalPalette.current.amberText
    val WarnFill: Color @Composable @ReadOnlyComposable get() = LocalPalette.current.warnFill
    val WarnEdge: Color @Composable @ReadOnlyComposable get() = LocalPalette.current.warnEdge
    val Red: Color @Composable @ReadOnlyComposable get() = LocalPalette.current.red
    val Selected: Color @Composable @ReadOnlyComposable get() = LocalPalette.current.selected
    val Hover: Color @Composable @ReadOnlyComposable get() = LocalPalette.current.hover
}

/**
 * The Miuix type scale a step smaller for a computer screen, read at arm's length rather than in the hand: 15 for
 * text and row titles (the phone's 17), 13 for the line under a title (the phone's 14). All in Inter ([BrandFonts]).
 */
private val DesktopText by lazy {
    val f = BrandFonts.Inter
    defaultTextStyles(
        main = TextStyle(fontFamily = f, fontSize = 15.sp, lineHeight = 22.sp),
        paragraph = TextStyle(fontFamily = f, fontSize = 15.sp, lineHeight = 23.sp),
        body1 = TextStyle(fontFamily = f, fontSize = 14.sp, lineHeight = 20.sp),
        body2 = TextStyle(fontFamily = f, fontSize = 13.sp, lineHeight = 18.sp),
        button = TextStyle(fontFamily = f, fontSize = 14.sp, fontWeight = FontWeight.Medium),
        footnote1 = TextStyle(fontFamily = f, fontSize = 12.sp, lineHeight = 16.sp),
        footnote2 = TextStyle(fontFamily = f, fontSize = 11.sp, lineHeight = 14.sp),
        headline1 = TextStyle(fontFamily = f, fontSize = 15.sp, lineHeight = 21.sp),
        headline2 = TextStyle(fontFamily = f, fontSize = 14.sp, lineHeight = 20.sp),
        subtitle = TextStyle(fontFamily = f, fontSize = 13.sp, fontWeight = FontWeight.Medium),
        title1 = TextStyle(fontFamily = f, fontSize = 30.sp, lineHeight = 38.sp),
        title2 = TextStyle(fontFamily = f, fontSize = 24.sp, lineHeight = 30.sp),
        title3 = TextStyle(fontFamily = f, fontSize = 18.sp, lineHeight = 24.sp),
        title4 = TextStyle(fontFamily = f, fontSize = 17.sp, lineHeight = 23.sp),
    )
}

/**
 * Cormorant Garamond for a place's big title: a fifth larger than the Inter size it replaces (its small letters are
 * shorter), regular weight. The window's words are English, so the serif always has its letters; names and text
 * in other scripts stay in Inter or the system font.
 */
private fun TextStyle.display(): TextStyle = copy(
    fontFamily = BrandFonts.Display,
    fontWeight = FontWeight.Normal,
    fontSize = fontSize * 1.2f,
    lineHeight = lineHeight * 1.2f,
)

/** Text styles for the window, on top of the Miuix scale. */
internal object Type {
    /** A place's big title (the phone's large titles are thin, not bold), in the display font. */
    val Display: TextStyle @Composable @ReadOnlyComposable get() = MiuixTheme.textStyles.title1.display()
    val Headline: TextStyle @Composable @ReadOnlyComposable get() = MiuixTheme.textStyles.title2.display()
    val Title: TextStyle @Composable @ReadOnlyComposable get() = MiuixTheme.textStyles.title4.copy(fontWeight = FontWeight.Medium)
    val RowStrong: TextStyle @Composable @ReadOnlyComposable get() = MiuixTheme.textStyles.headline1.copy(fontWeight = FontWeight.Medium)
    val Body: TextStyle @Composable @ReadOnlyComposable get() = MiuixTheme.textStyles.main
    val Summary: TextStyle @Composable @ReadOnlyComposable get() = MiuixTheme.textStyles.body2
    val Label: TextStyle @Composable @ReadOnlyComposable get() = MiuixTheme.textStyles.body2.copy(fontWeight = FontWeight.Medium)
    val Small: TextStyle @Composable @ReadOnlyComposable get() = MiuixTheme.textStyles.footnote1
    /** Code, commands and addresses: Roboto Mono at the size of the line under a title. */
    val Mono: TextStyle @Composable @ReadOnlyComposable get() = MiuixTheme.textStyles.body2.copy(fontFamily = BrandFonts.Mono)
}

/** Miuix light or dark, with the window's palette for [backdrop]. */
@Composable
internal fun DesktopTheme(dark: Boolean, backdrop: Backdrop, content: @Composable () -> Unit) {
    val controller = remember(dark) { ThemeController(if (dark) ColorSchemeMode.Dark else ColorSchemeMode.Light) }
    MiuixTheme(controller = controller, textStyles = DesktopText) {
        val palette = remember(dark, backdrop) { palette(dark, backdrop != Backdrop.Solid) }
        CompositionLocalProvider(LocalPalette provides palette, content = content)
    }
}

/** A scrolling column with the Miuix scroll bar at its right edge. */
@OptIn(ExperimentalScrollBarApi::class)
@Composable
internal fun ScrollArea(modifier: Modifier = Modifier, content: @Composable BoxScope.() -> Unit) {
    val scroll = rememberScrollState()
    Box(modifier.verticalScrollBar(scroll)) {
        Box(Modifier.fillMaxSize().verticalScroll(scroll), content = content)
    }
}

/** Text with the parts between ** in a stronger weight, for the names of buttons and settings. */
@Composable
internal fun bolded(text: String): AnnotatedString {
    val strong = Ink.Text
    return remember(text, strong) {
        buildAnnotatedString {
            text.split("**").forEachIndexed { i, part ->
                if (i % 2 == 1) withStyle(SpanStyle(fontWeight = FontWeight.SemiBold, color = strong)) { append(part) } else append(part)
            }
        }
    }
}

/** A Miuix group title, in the blue-grey of the phone's settings pages. */
@Composable
internal fun Section(text: String, modifier: Modifier = Modifier) {
    SmallTitle(text = text, modifier = modifier, insideMargin = PaddingValues(start = 16.dp, end = 16.dp, top = 20.dp, bottom = 8.dp))
}

/** A Miuix card (rows inside stack without dividers). */
@Composable
internal fun Group(modifier: Modifier = Modifier, color: Color = Ink.Card, padding: Dp = 0.dp, content: @Composable ColumnScope.() -> Unit) {
    Card(
        modifier = modifier.fillMaxWidth(),
        insideMargin = PaddingValues(padding),
        colors = CardDefaults.defaultColors(color = color, contentColor = Ink.Text),
        content = content,
    )
}

/** A card tinted amber with an amber edge, for what needs a look (ATOM asking first, a firewall in the way). */
@Composable
internal fun WarnCard(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    val shape = RoundedCornerShape(16.dp)
    Column(
        modifier.fillMaxWidth().clip(shape).background(Ink.WarnFill).border(1.dp, Ink.WarnEdge, shape).padding(18.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        content = content,
    )
}

private val ButtonPadding = PaddingValues(horizontal = 18.dp, vertical = 9.dp)

/** The one main action of a place: the Miuix primary button, white on blue. */
@Composable
internal fun MainButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, icon: ImageVector? = null) {
    Button(
        onClick = onClick,
        modifier = modifier.pointerHoverIcon(if (enabled) PointerIcon.Hand else PointerIcon.Default),
        enabled = enabled,
        cornerRadius = 14.dp,
        minWidth = 0.dp,
        minHeight = 38.dp,
        colors = ButtonDefaults.buttonColorsPrimary(),
        insideMargin = ButtonPadding,
    ) { ButtonContent(text, icon) }
}

/** A quieter action: the Miuix grey button. */
@Composable
internal fun SoftButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, icon: ImageVector? = null) {
    Button(
        onClick = onClick,
        modifier = modifier.pointerHoverIcon(if (enabled) PointerIcon.Hand else PointerIcon.Default),
        enabled = enabled,
        cornerRadius = 14.dp,
        minWidth = 0.dp,
        minHeight = 38.dp,
        colors = ButtonDefaults.buttonColors(),
        insideMargin = ButtonPadding,
    ) { ButtonContent(text, icon) }
}

@Composable
private fun RowScope.ButtonContent(text: String, icon: ImageVector?) {
    if (icon != null) {
        Icon(icon, null, Modifier.size(17.dp))
        Spacer(Modifier.width(7.dp))
    }
    Text(text, style = MiuixTheme.textStyles.button, maxLines = 1)
}

/** A text-only action, such as Skip or Unlink, in the accent colour unless told otherwise. */
@Composable
internal fun LinkButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, color: Color = Ink.Accent, enabled: Boolean = true) {
    val hover = remember { MutableInteractionSource() }
    val hovered by hover.collectIsHoveredAsState()
    Box(
        modifier
            .clip(RoundedCornerShape(12.dp))
            .background(if (hovered && enabled) Ink.Hover else Color.Transparent)
            .hoverable(hover)
            .clickable(enabled = enabled, onClick = onClick)
            .pointerHoverIcon(if (enabled) PointerIcon.Hand else PointerIcon.Default)
            .padding(horizontal = 12.dp, vertical = 8.dp),
    ) {
        Text(text, style = MiuixTheme.textStyles.button, color = if (enabled) color else Ink.Faint)
    }
}

/** A round dot: green when connected, amber when waiting, grey when there is nothing. */
@Composable
internal fun Dot(color: Color, size: Dp = 8.dp, modifier: Modifier = Modifier) {
    Box(modifier.size(size).clip(CircleShape).background(color))
}

/** A glyph in a soft rounded tile, for the start of a row. */
@Composable
internal fun GlyphTile(icon: ImageVector, tint: Color = Ink.Accent, fill: Color = Ink.AccentSoft, size: Dp = 38.dp) {
    Box(Modifier.size(size).clip(RoundedCornerShape(size * 0.3f)).background(fill), contentAlignment = Alignment.Center) {
        Icon(icon, null, Modifier.size(size * 0.52f), tint = tint)
    }
}

/** A hairline along the bottom (or top) edge. */
@Composable
internal fun Modifier.hairline(top: Boolean = false): Modifier {
    val color = Ink.Edge
    return drawBehind {
        val y = if (top) 0f else size.height - 0.5f
        drawLine(color, Offset(0f, y), Offset(size.width, y), strokeWidth = 1f)
    }
}

/**
 * Frosted glass over what scrolls under it ([state]'s sources): a blur of the content, tinted with the page colour so
 * text on top stays readable. Opaque page colour underneath, so the sharp content never shows through the blur.
 */
@Composable
internal fun Modifier.frosted(state: HazeState): Modifier {
    val base = Ink.PageSolid
    val dark = Ink.Dark
    val style = remember(base, dark) {
        HazeBlurStyle {
            blurEnabled(true)
            blurRadius(24.dp)
            noiseFactor(0f)
            backgroundColor(base)
            colorEffects(listOf(HazeColorEffect.tint(base.copy(alpha = if (dark) 0.76f else 0.74f))))
            fallbackColorEffect(HazeColorEffect.tint(base.copy(alpha = 0.95f)))
        }
    }
    return hazeBlur(HazeInput.Sources(state), style)
}

private val coin by lazy { appIcon() }

/** The ATOM coin, round, or the letter A when the picture is missing. */
@Composable
internal fun Coin(size: Dp) {
    val icon = coin
    if (icon != null) {
        Image(icon, "ATOM", Modifier.size(size).clip(CircleShape))
    } else {
        Box(Modifier.size(size).clip(CircleShape).background(Ink.Raised), contentAlignment = Alignment.Center) {
            Text("A", color = Ink.Text, fontWeight = FontWeight.SemiBold)
        }
    }
}

/** Line glyphs for the window, drawn on a 24 grid with round caps. */
internal object Glyphs {
    val Chat by lazy { stroke("Chat", "M5,4.5h14a2.5,2.5 0,0 1,2.5,2.5v8a2.5,2.5 0,0 1,-2.5,2.5h-7l-4.5,3.5v-3.5H5a2.5,2.5 0,0 1,-2.5,-2.5V7A2.5,2.5 0,0 1,5 4.5z") }
    val Phone by lazy { stroke("Phone", "M8.5,2.5h7a2.5,2.5 0,0 1,2.5,2.5v14a2.5,2.5 0,0 1,-2.5,2.5h-7a2.5,2.5 0,0 1,-2.5,-2.5V5a2.5,2.5 0,0 1,2.5,-2.5zM10.5,18.5h3") }
    val Spark by lazy { stroke("Spark", "M11,3.5c0.6,4.3 2.7,6.4 7,7c-4.3,0.6 -6.4,2.7 -7,7c-0.6,-4.3 -2.7,-6.4 -7,-7c4.3,-0.6 6.4,-2.7 7,-7zM18.5,15v5M16,17.5h5") }
    val ArrowUp by lazy { stroke("ArrowUp", "M12,19V5.5M6.5,11L12,5.5L17.5,11", 2.2f) }
    val Check by lazy { stroke("Check", "M5,12.5l4.5,4.5L19,7.5", 2f) }
    val Warning by lazy { stroke("Warning", "M12,4.2L21.2,19.5H2.8zM12,10v4.2M12,16.9v0.01", 1.8f) }
    val Info by lazy { stroke("Info", "M12,3a9,9 0,1 1,0 18a9,9 0,1 1,0 -18zM12,11v5.5M12,7.8v0.01") }
    val Plus by lazy { stroke("Plus", "M12,5v14M5,12h14", 2f) }
    val NewChat by lazy { stroke("NewChat", "M11,4.5H7a3,3 0,0 0,-3,3v9.5a3,3 0,0 0,3,3h9.5a3,3 0,0 0,3,-3v-4M18,3.6l2.4,2.4l-8.2,8.2l-3.2,0.8l0.8,-3.2z") }
    val Key by lazy { stroke("Key", "M15,4.5a4.5,4.5 0,1 1,0 9a4.5,4.5 0,1 1,0 -9zM11.8,12.2L4,20M6.8,17.2l2.5,2.5M15,8.2v0.01") }
    val Chip by lazy { stroke("Chip", "M8,7h8a1,1 0,0 1,1,1v8a1,1 0,0 1,-1,1H8a1,1 0,0 1,-1,-1V8a1,1 0,0 1,1,-1zM10,3.5V7M14,3.5V7M10,17v3.5M14,17v3.5M3.5,10H7M3.5,14H7M17,10h3.5M17,14h3.5") }
    val Shield by lazy { stroke("Shield", "M12,3l7.5,3v5.5c0,4.5 -3.2,8 -7.5,9.5c-4.3,-1.5 -7.5,-5 -7.5,-9.5V6zM9,12l2.2,2.2L15.5,10") }
    val Computer by lazy { stroke("Computer", "M5,4.5h14a1.5,1.5 0,0 1,1.5,1.5v9.5h-17V6A1.5,1.5 0,0 1,5 4.5zM2,19h20") }
    val Wifi by lazy { stroke("Wifi", "M2.5,9a14,14 0,0 1,19 0M5.5,12.5a9.5,9.5 0,0 1,13 0M8.5,16a5,5 0,0 1,7 0M12,19.5v0.01", 1.8f) }
    val Refresh by lazy { stroke("Refresh", "M19.5,12a7.5,7.5 0,1 1,-2.2 -5.3M19.5,4.5v4h-4") }
    val Chevron by lazy { stroke("Chevron", "M7,9.5l5,5l5,-5", 1.8f) }
    val ChevronRight by lazy { stroke("ChevronRight", "M9.5,6l6,6l-6,6", 1.8f) }
    val Arrow by lazy { stroke("Arrow", "M5,12h13M13,7l5,5l-5,5", 1.8f) }
    val Close by lazy { stroke("Close", "M7,7l10,10M17,7L7,17", 1.6f) }
    val Minus by lazy { stroke("Minus", "M6,12h12", 1.6f) }
    val Expand by lazy { stroke("Expand", "M8,8l8,8M8,8v5M8,8h5M16,16v-5M16,16h-5", 1.6f) }
    val Search by lazy { stroke("Search", "M10.5,4a6.5,6.5 0,1 1,0 13a6.5,6.5 0,1 1,0 -13zM15.3,15.3L20,20", 1.8f) }
    val Clock by lazy { stroke("Clock", "M12,3a9,9 0,1 1,0 18a9,9 0,1 1,0 -18zM12,7.5V12l3,2") }
    val History by lazy { stroke("History", "M4.5,12a7.5,7.5 0,1 0,2.2 -5.3M4.5,4.5v3.5h3.5M12,8v4l2.5,1.5") }
    val Memory by lazy { stroke("Memory", "M9,18h6M10,21h4M12,3a6,6 0,0 1,3.5 10.9c-0.6,0.5 -1,1.2 -1,2V16h-5v-0.1c0,-0.8 -0.4,-1.5 -1,-2A6,6 0,0 1,12 3z") }
    val Trash by lazy { stroke("Trash", "M4.5,7h15M9.5,7V4.5h5V7M6.5,7l1,13h9l1,-13M10,11v5.5M14,11v5.5") }
    val Play by lazy { stroke("Play", "M8,5.5v13l10,-6.5z") }
    val Pause by lazy { stroke("Pause", "M8.5,5.5v13M15.5,5.5v13", 2f) }
    val Bell by lazy { stroke("Bell", "M6,16.5V11a6,6 0,0 1,12 0v5.5l1.5,1.5h-15zM10,20.5h4") }
    val Download by lazy { stroke("Download", "M12,4v11M7.5,10.5L12,15l4.5,-4.5M5,19.5h14", 1.8f) }
    val Clip by lazy { stroke("Clip", "M19,11.5l-7.1,7.1a4.5,4.5 0,0 1,-6.4 -6.4l7.8,-7.8a3,3 0,0 1,4.2 4.2l-7.4,7.4a1.5,1.5 0,0 1,-2.1 -2.1l6.7,-6.7", 1.7f) }
    val Picture by lazy { stroke("Picture", "M5,4.5h14a1.5,1.5 0,0 1,1.5,1.5v12a1.5,1.5 0,0 1,-1.5,1.5H5A1.5,1.5 0,0 1,3.5 18V6A1.5,1.5 0,0 1,5 4.5zM3.5,16l5,-5l4,4l2.5,-2.5l5.5,5.5M15.5,8.5v0.01", 1.6f) }
    val Mic by lazy { stroke("Mic", "M12,3.5a3,3 0,0 1,3,3v5a3,3 0,0 1,-6,0v-5a3,3 0,0 1,3,-3zM6,11.5a6,6 0,0 0,12,0M12,17.5v3M9,20.5h6", 1.7f) }
    val File by lazy { stroke("File", "M7,3.5h6.5l4.5,4.5v11a1.5,1.5 0,0 1,-1.5,1.5h-9.5A1.5,1.5 0,0 1,5.5 19V5A1.5,1.5 0,0 1,7 3.5zM13.5,3.5V8h4.5", 1.6f) }

    private fun stroke(name: String, path: String, width: Float = 1.7f): ImageVector =
        ImageVector.Builder(name = name, defaultWidth = 24.dp, defaultHeight = 24.dp, viewportWidth = 24f, viewportHeight = 24f)
            .addPath(
                pathData = addPathNodes(path),
                fill = null,
                stroke = SolidColor(Color.Black),
                strokeLineWidth = width,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            )
            .build()
}
