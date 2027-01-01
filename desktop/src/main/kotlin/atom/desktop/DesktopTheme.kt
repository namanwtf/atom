package atom.desktop

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.LocalScrollbarStyle
import androidx.compose.foundation.ScrollbarStyle
import androidx.compose.foundation.VerticalScrollbar
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.rememberScrollbarAdapter
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withStyle
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Shapes
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * The window's look, after the phone app's monochrome house style: white on near-black, quiet grey cards with a faint
 * edge, green for connected and amber for what needs a look.
 */
internal object Ink {
    val Page = Color(0xFF0C0C0E)
    val Side = Color(0xFF080809)
    val Card = Color(0xFF17171A)
    val CardHigh = Color(0xFF202024)
    val Raised = Color(0xFF2A2A2F)
    val Edge = Color(0x1FFFFFFF)
    val Text = Color(0xFFF4F4F6)
    val Muted = Color(0xFFA1A1AA)
    val Faint = Color(0xFF71717A)
    val Green = Color(0xFF3FB950)
    val Amber = Color(0xFFF9AB00)
    val Red = Color(0xFFFF7B72)
}

private val DesktopColors = darkColorScheme(
    primary = Ink.Text,
    onPrimary = Ink.Page,
    primaryContainer = Color(0xFF26262A),
    onPrimaryContainer = Ink.Text,
    secondary = Ink.Muted,
    onSecondary = Ink.Page,
    secondaryContainer = Ink.Raised,
    onSecondaryContainer = Ink.Text,
    background = Ink.Page,
    onBackground = Ink.Text,
    surface = Ink.Page,
    onSurface = Ink.Text,
    surfaceVariant = Ink.CardHigh,
    onSurfaceVariant = Ink.Muted,
    surfaceContainerLowest = Ink.Side,
    surfaceContainerLow = Ink.Card,
    surfaceContainer = Ink.Card,
    surfaceContainerHigh = Ink.CardHigh,
    surfaceContainerHighest = Ink.Raised,
    outline = Color(0xFF3F3F46),
    outlineVariant = Color(0xFF2A2A2F),
    error = Ink.Red,
    onError = Ink.Page,
)

private val DesktopType = Typography().let { base ->
    base.copy(
        headlineMedium = base.headlineMedium.copy(fontWeight = FontWeight.SemiBold, fontSize = 28.sp, lineHeight = 34.sp),
        headlineSmall = base.headlineSmall.copy(fontWeight = FontWeight.SemiBold, fontSize = 22.sp, lineHeight = 28.sp),
        titleLarge = base.titleLarge.copy(fontWeight = FontWeight.SemiBold, fontSize = 20.sp),
        titleMedium = base.titleMedium.copy(fontWeight = FontWeight.SemiBold, fontSize = 16.sp, lineHeight = 22.sp, letterSpacing = 0.sp),
        titleSmall = base.titleSmall.copy(fontWeight = FontWeight.SemiBold, fontSize = 14.sp, lineHeight = 20.sp, letterSpacing = 0.sp),
        bodyLarge = base.bodyLarge.copy(fontSize = 15.sp, lineHeight = 22.sp, letterSpacing = 0.sp),
        bodyMedium = base.bodyMedium.copy(fontSize = 14.sp, lineHeight = 20.sp, letterSpacing = 0.sp),
        bodySmall = base.bodySmall.copy(fontSize = 12.5.sp, lineHeight = 18.sp, letterSpacing = 0.sp),
        labelLarge = base.labelLarge.copy(fontWeight = FontWeight.SemiBold, fontSize = 14.sp, letterSpacing = 0.sp),
        labelMedium = base.labelMedium.copy(fontWeight = FontWeight.Medium, fontSize = 12.sp, letterSpacing = 0.sp),
    )
}

private val DesktopShapes = Shapes(
    extraSmall = RoundedCornerShape(8.dp),
    small = RoundedCornerShape(10.dp),
    medium = RoundedCornerShape(14.dp),
    large = RoundedCornerShape(18.dp),
    extraLarge = RoundedCornerShape(24.dp),
)

private val DesktopScrollbar = ScrollbarStyle(
    minimalHeight = 24.dp,
    thickness = 8.dp,
    shape = RoundedCornerShape(4.dp),
    hoverDurationMillis = 250,
    unhoverColor = Color.White.copy(alpha = 0.14f),
    hoverColor = Color.White.copy(alpha = 0.34f),
)

@Composable
internal fun DesktopTheme(content: @Composable () -> Unit) =
    MaterialTheme(colorScheme = DesktopColors, typography = DesktopType, shapes = DesktopShapes) {
        CompositionLocalProvider(LocalScrollbarStyle provides DesktopScrollbar, content = content)
    }

/** A scrolling column with a scroll bar at its right edge. */
@Composable
internal fun ScrollArea(modifier: Modifier = Modifier, content: @Composable BoxScope.() -> Unit) {
    val scroll = rememberScrollState()
    Box(modifier) {
        Box(Modifier.fillMaxSize().verticalScroll(scroll), content = content)
        VerticalScrollbar(rememberScrollbarAdapter(scroll), Modifier.align(Alignment.CenterEnd).fillMaxHeight().padding(vertical = 4.dp, horizontal = 2.dp))
    }
}

/** Text with the parts between ** in bold, for the names of buttons and settings. */
internal fun bolded(text: String): AnnotatedString = buildAnnotatedString {
    text.split("**").forEachIndexed { i, part ->
        if (i % 2 == 1) withStyle(SpanStyle(fontWeight = FontWeight.SemiBold, color = Ink.Text)) { append(part) } else append(part)
    }
}

/** A rounded panel with a faint edge. */
@Composable
internal fun Panel(
    modifier: Modifier = Modifier,
    color: Color = Ink.Card,
    edge: Color = Ink.Edge,
    padding: Dp = 20.dp,
    content: @Composable ColumnScope.() -> Unit,
) {
    val shape = RoundedCornerShape(18.dp)
    Column(
        modifier.clip(shape).background(color).border(1.dp, edge, shape).padding(padding),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        content = content,
    )
}

private val ButtonShape = RoundedCornerShape(12.dp)
private val ButtonPadding = PaddingValues(horizontal = 18.dp, vertical = 10.dp)

/** The one main action of a place: white with dark text. */
@Composable
internal fun MainButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, icon: ImageVector? = null) {
    Button(
        onClick = onClick,
        enabled = enabled,
        shape = ButtonShape,
        contentPadding = ButtonPadding,
        colors = ButtonDefaults.buttonColors(disabledContainerColor = Ink.Raised, disabledContentColor = Ink.Faint),
        modifier = modifier.defaultMinSize(minHeight = 42.dp).pointerHoverIcon(PointerIcon.Hand),
    ) {
        if (icon != null) {
            Icon(icon, null, Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
        }
        Text(text, style = MaterialTheme.typography.labelLarge)
    }
}

/** A quieter action next to a [MainButton]. */
@Composable
internal fun SoftButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, icon: ImageVector? = null, color: Color = Ink.Text) {
    OutlinedButton(
        onClick = onClick,
        enabled = enabled,
        shape = ButtonShape,
        contentPadding = ButtonPadding,
        border = BorderStroke(1.dp, if (enabled) Color(0x33FFFFFF) else Ink.Edge),
        colors = ButtonDefaults.outlinedButtonColors(contentColor = color, disabledContentColor = Ink.Faint),
        modifier = modifier.defaultMinSize(minHeight = 42.dp).pointerHoverIcon(PointerIcon.Hand),
    ) {
        if (icon != null) {
            Icon(icon, null, Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
        }
        Text(text, style = MaterialTheme.typography.labelLarge)
    }
}

/** A text-only action, such as Skip. */
@Composable
internal fun LinkButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, color: Color = Ink.Muted, enabled: Boolean = true) {
    val hover = remember { MutableInteractionSource() }
    val hovered by hover.collectIsHoveredAsState()
    Box(
        modifier
            .clip(RoundedCornerShape(10.dp))
            .background(if (hovered && enabled) Color(0x14FFFFFF) else Color.Transparent)
            .hoverable(hover)
            .clickable(enabled = enabled, onClick = onClick)
            .pointerHoverIcon(PointerIcon.Hand)
            .padding(horizontal = 12.dp, vertical = 8.dp),
    ) {
        Text(text, style = MaterialTheme.typography.labelLarge, color = if (enabled) color else Ink.Faint)
    }
}

/** A switch row: what it allows, in bold, and a short line under it. */
@Composable
internal fun SwitchRow(title: String, detail: String?, on: Boolean, change: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).clickable { change(!on) }.padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f).padding(end = 16.dp)) {
            Text(title, style = MaterialTheme.typography.bodyMedium, color = Ink.Text)
            if (detail != null) Text(detail, style = MaterialTheme.typography.bodySmall, color = Ink.Faint)
        }
        Switch(
            checked = on,
            onCheckedChange = change,
            colors = SwitchDefaults.colors(
                checkedTrackColor = Ink.Green,
                checkedThumbColor = Color.White,
                uncheckedTrackColor = Ink.Raised,
                uncheckedThumbColor = Ink.Muted,
                uncheckedBorderColor = Color(0xFF3F3F46),
            ),
        )
    }
}

/** A round dot: green when connected, amber when waiting, grey when there is nothing. */
@Composable
internal fun Dot(color: Color, size: Dp = 8.dp, modifier: Modifier = Modifier) {
    Box(modifier.size(size).clip(CircleShape).background(color))
}

/** A glyph in a soft round tile, for the start of a card. */
@Composable
internal fun GlyphTile(icon: ImageVector, tint: Color = Ink.Text, fill: Color = Color(0x14FFFFFF), size: Dp = 40.dp) {
    Box(Modifier.size(size).clip(RoundedCornerShape(12.dp)).background(fill), contentAlignment = Alignment.Center) {
        Icon(icon, null, Modifier.size(size * 0.5f), tint = tint)
    }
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
    val Arrow by lazy { stroke("Arrow", "M5,12h13M13,7l5,5l-5,5", 1.8f) }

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
