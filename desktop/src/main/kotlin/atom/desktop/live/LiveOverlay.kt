package atom.desktop.live

import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import atom.desktop.BrandFonts

/** What the pill's buttons do; the session in the app, a recorder in tests. */
interface LiveActions {
    fun send(text: String)
    fun stop()
    fun mute()
    fun end()
    fun answer(yes: Boolean)
    fun done()
    fun mode(mode: LiveMode)
    fun settings(pane: SettingsPane)
}

/** The HyperOS-style glass the overlays share: a dark, see-through card with a soft light edge and a deep shadow. */
internal object Glass {
    val Fill = Color(0xCC16161A)
    val FillHigh = Color(0xE61D1D22)
    val Edge = Color(0x2EFFFFFF)
    val Sheen = Brush.verticalGradient(listOf(Color(0x1FFFFFFF), Color(0x00FFFFFF)))
    val Chip = Color(0x1FFFFFFF)
    val ChipHover = Color(0x33FFFFFF)
    val Text = Color(0xFFF5F5F7)
    val Muted = Color(0xFFB4B4BC)
    val Faint = Color(0xFF85858F)
    val Stop = Color(0xFFFF5F57)
    val Warm = Color(0xFFFFC65C)
    val Blue = Color(0xFF3B8BFF)
    val Shape = RoundedCornerShape(30.dp)
    val Inner = RoundedCornerShape(20.dp)
}

/** Line glyphs for the overlay, drawn on a 24 grid with round ends. */
internal object LiveGlyphs {
    val Mic by lazy { g("LiveMic", "M12,3.5a3,3 0,0 1,3,3v5a3,3 0,0 1,-6,0v-5a3,3 0,0 1,3,-3zM6,11.5a6,6 0,0 0,12,0M12,17.5v3") }
    val MicOff by lazy { g("LiveMicOff", "M12,3.5a3,3 0,0 1,3,3v5a3,3 0,0 1,-6,0v-5a3,3 0,0 1,3,-3zM6,11.5a6,6 0,0 0,12,0M12,17.5v3M4,4l16,16") }
    val StopSq by lazy { g("LiveStopSq", "M8,8h8v8h-8z", 2.2f) }
    val Close by lazy { g("LiveClose", "M7,7l10,10M17,7l-10,10", 2f) }
    val Send by lazy { g("LiveSend", "M12,19V5.5M6.5,11L12,5.5L17.5,11", 2.2f) }
    val Lock by lazy { g("LiveLock", "M7,11h10a1.5,1.5 0,0 1,1.5,1.5v6a1.5,1.5 0,0 1,-1.5,1.5H7a1.5,1.5 0,0 1,-1.5,-1.5v-6A1.5,1.5 0,0 1,7 11zM8.5,11V8a3.5,3.5 0,0 1,7,0v3") }
    val Keyboard by lazy { g("LiveKeyboard", "M4,7h16a1.5,1.5 0,0 1,1.5,1.5v7a1.5,1.5 0,0 1,-1.5,1.5H4a1.5,1.5 0,0 1,-1.5,-1.5v-7A1.5,1.5 0,0 1,4 7zM7,14.5h10M7,10.5h0.01M10.3,10.5h0.01M13.6,10.5h0.01M17,10.5h0.01") }

    private fun g(name: String, path: String, width: Float = 1.8f): ImageVector =
        ImageVector.Builder(name = name, defaultWidth = 24.dp, defaultHeight = 24.dp, viewportWidth = 24f, viewportHeight = 24f)
            .addPath(pathData = addPathNodes(path), fill = null, stroke = SolidColor(Color.Black), strokeLineWidth = width, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round)
            .build()
}

/** The pill's width. */
val PILL_WIDTH: Dp = 468.dp

/**
 * The Live pill: Lumen, what ATOM is doing in a few words ("Opening Safari…"), what the user said, and the buttons
 * (microphone, Stop, end). Under it, the box to type in at any moment, a question when ATOM needs an OK, the "Done"
 * of a guide step, anything the computer must allow first, and the promise that nothing is kept.
 * [frozenAt] draws Lumen at one fixed moment (pictures in tests).
 */
@Composable
fun LivePill(ui: LiveUi, actions: LiveActions, typed: String, onTyped: (String) -> Unit, modifier: Modifier = Modifier, frozenAt: Float? = null) {
    Column(
        modifier.width(PILL_WIDTH).padding(10.dp)
            .shadow(24.dp, Glass.Shape, ambientColor = Color.Black, spotColor = Color.Black)
            .clip(Glass.Shape).background(Glass.Fill).background(Glass.Sheen).border(1.dp, Glass.Edge, Glass.Shape)
            .animateContentSize().padding(horizontal = 14.dp, vertical = 12.dp),
    ) {
        Header(ui, actions, frozenAt)
        ui.question?.let { q -> Spacer(Modifier.height(10.dp)); QuestionCard(q, actions) }
        ui.guide?.let { g -> Spacer(Modifier.height(10.dp)); GuideCard(g, actions) }
        ui.problems.forEach { p -> Spacer(Modifier.height(8.dp)); ProblemCard(p, actions) }
        Spacer(Modifier.height(10.dp))
        TypeBox(ui, typed, onTyped, actions)
        Spacer(Modifier.height(8.dp))
        Footer(ui)
    }
}

@Composable
private fun Header(ui: LiveUi, actions: LiveActions, frozenAt: Float?) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(46.dp).clip(CircleShape).background(Color(0x14FFC65C)), contentAlignment = Alignment.Center) {
            DesktopLumen(lumenMood(ui), Modifier.size(40.dp), frozenAt = frozenAt)
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                LText(status(ui).uppercase(), color = statusColor(ui), fontSize = 10.5.sp, fontWeight = FontWeight.Bold, letterSpacing = 0.9.sp)
                if (ui.question == null) {
                    Spacer(Modifier.width(8.dp))
                    ModeChips(ui.mode, actions)
                }
            }
            Spacer(Modifier.height(2.dp))
            LText(
                ui.doing ?: ui.said.ifBlank { Captions.waiting(ui) },
                color = Glass.Text, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, lineHeight = 20.sp, maxLines = 3, overflow = TextOverflow.Ellipsis,
            )
            if (ui.heard.isNotBlank()) {
                LText("You: ${ui.heard}", color = Glass.Faint, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        Spacer(Modifier.width(8.dp))
        if (ui.voice !is VoiceKind.TypeOnly) {
            RoundButton(if (ui.muted) LiveGlyphs.MicOff else LiveGlyphs.Mic, if (ui.muted) "Unmute" else "Mute", tint = if (ui.muted) Glass.Stop else Glass.Text, onClick = actions::mute)
            Spacer(Modifier.width(6.dp))
        }
        val busy = ui.phase == LivePhase.Thinking || ui.phase == LivePhase.Acting || ui.phase == LivePhase.Guiding || ui.phase == LivePhase.Asking
        if (busy) {
            RoundButton(LiveGlyphs.StopSq, "Stop", tint = Color.White, fill = Glass.Stop, onClick = actions::stop)
            Spacer(Modifier.width(6.dp))
        }
        RoundButton(LiveGlyphs.Close, "End Live", tint = Glass.Muted, onClick = actions::end)
    }
}

internal fun status(ui: LiveUi): String = when {
    ui.question != null -> "Needs your OK"
    ui.phase == LivePhase.Guiding -> "Your turn"
    ui.phase == LivePhase.Acting -> "Working"
    ui.phase == LivePhase.Thinking -> "Thinking"
    ui.phase == LivePhase.Speaking -> "Speaking"
    ui.phase == LivePhase.Hearing -> "Hearing you"
    ui.muted -> "Muted"
    ui.listening -> "Listening"
    else -> "Live"
}

private fun statusColor(ui: LiveUi): Color = when {
    ui.question != null -> Glass.Warm
    ui.phase == LivePhase.Acting || ui.phase == LivePhase.Thinking -> Glass.Blue
    ui.phase == LivePhase.Guiding -> Glass.Warm
    ui.muted -> Glass.Stop
    else -> Color(0xFF4ADE80)
}

@Composable
private fun ModeChips(mode: LiveMode, actions: LiveActions) {
    Row(Modifier.clip(RoundedCornerShape(10.dp)).background(Color(0x14FFFFFF)).padding(2.dp)) {
        listOf(LiveMode.Do to "Do it", LiveMode.Guide to "Show me").forEach { (m, label) ->
            val on = m == mode
            LText(
                label,
                color = if (on) Color(0xFF111114) else Glass.Muted,
                fontSize = 10.5.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                softWrap = false,
                modifier = Modifier.clip(RoundedCornerShape(8.dp)).background(if (on) Glass.Text else Color.Transparent)
                    .clickable { actions.mode(m) }.pointerHoverIcon(PointerIcon.Hand).padding(horizontal = 8.dp, vertical = 2.dp),
            )
        }
    }
}

@Composable
private fun RoundButton(icon: ImageVector, label: String, tint: Color, fill: Color = Glass.Chip, onClick: () -> Unit) {
    Box(
        Modifier.size(36.dp).clip(CircleShape).background(fill).clickable(onClickLabel = label, onClick = onClick).pointerHoverIcon(PointerIcon.Hand),
        contentAlignment = Alignment.Center,
    ) {
        LIcon(icon, label, Modifier.size(18.dp), tint = tint)
    }
}

@Composable
private fun PillButton(text: String, primary: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Box(
        modifier.heightIn(min = 36.dp).clip(RoundedCornerShape(18.dp)).background(if (primary) Glass.Text else Glass.Chip)
            .clickable(onClick = onClick).pointerHoverIcon(PointerIcon.Hand).padding(horizontal = 16.dp, vertical = 8.dp),
        contentAlignment = Alignment.Center,
    ) {
        LText(text, color = if (primary) Color(0xFF111114) else Glass.Text, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
private fun QuestionCard(q: LiveQuestion, actions: LiveActions) {
    Column(Modifier.fillMaxWidth().clip(Glass.Inner).background(Color(0x1FFFC65C)).border(1.dp, Color(0x40FFC65C), Glass.Inner).padding(14.dp)) {
        LText(q.action, color = Glass.Text, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, maxLines = 3, overflow = TextOverflow.Ellipsis)
        if (q.reason.isNotBlank()) LText(q.reason, color = Glass.Muted, fontSize = 12.sp, maxLines = 3, overflow = TextOverflow.Ellipsis)
        Spacer(Modifier.height(10.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            PillButton("Don't", primary = false, modifier = Modifier.weight(1f)) { actions.answer(false) }
            PillButton("Allow", primary = true, modifier = Modifier.weight(1f)) { actions.answer(true) }
        }
        Spacer(Modifier.height(6.dp))
        LText("Only a click here says yes.", color = Glass.Faint, fontSize = 11.sp)
    }
}

@Composable
private fun GuideCard(g: GuideMark, actions: LiveActions) {
    Row(
        Modifier.fillMaxWidth().clip(Glass.Inner).background(Color(0x14FFFFFF)).padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(26.dp).clip(CircleShape).background(Glass.Warm), contentAlignment = Alignment.Center) {
            LText("${g.step}", color = Color(0xFF3A2406), fontSize = 13.sp, fontWeight = FontWeight.Bold)
        }
        Spacer(Modifier.width(10.dp))
        LText("Click the lit-up spot", color = Glass.Muted, fontSize = 13.sp, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
        Spacer(Modifier.width(8.dp))
        PillButton("Just do it", primary = false) { actions.mode(LiveMode.Do) }
        Spacer(Modifier.width(6.dp))
        PillButton("Done", primary = true) { actions.done() }
    }
}

@Composable
private fun ProblemCard(p: LiveProblem, actions: LiveActions) {
    Row(
        Modifier.fillMaxWidth().clip(Glass.Inner).background(Color(0x1AFF5F57)).padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            LText(p.what, color = Glass.Text, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
            LText(p.fix, color = Glass.Muted, fontSize = 12.sp)
        }
        p.pane?.let { pane ->
            Spacer(Modifier.width(8.dp))
            PillButton("Open Settings", primary = true) { actions.settings(pane) }
        }
    }
}

@Composable
private fun TypeBox(ui: LiveUi, typed: String, onTyped: (String) -> Unit, actions: LiveActions) {
    val send = {
        if (typed.isNotBlank()) {
            actions.send(typed)
            onTyped("")
        }
    }
    Row(
        Modifier.fillMaxWidth().clip(Glass.Inner).background(Color(0x12FFFFFF)).border(1.dp, Color(0x1AFFFFFF), Glass.Inner).padding(start = 14.dp, end = 5.dp, top = 5.dp, bottom = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        LIcon(LiveGlyphs.Keyboard, null, Modifier.size(16.dp), tint = Glass.Faint)
        Spacer(Modifier.width(10.dp))
        Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
            if (typed.isEmpty()) {
                LText(if (ui.mode == LiveMode.Guide) "Type what you want to learn…" else "Type to ATOM…", color = Glass.Faint, fontSize = 14.sp)
            }
            BasicTextField(
                value = typed,
                onValueChange = onTyped,
                singleLine = true,
                textStyle = TextStyle(fontFamily = BrandFonts.Inter, color = Glass.Text, fontSize = 14.sp),
                cursorBrush = SolidColor(Glass.Text),
                modifier = Modifier.fillMaxWidth().onPreviewKeyEvent { e ->
                    if (e.type == KeyEventType.KeyDown && e.key == Key.Enter && !e.isShiftPressed) {
                        send()
                        true
                    } else false
                },
            )
        }
        Spacer(Modifier.width(6.dp))
        Box(
            Modifier.size(32.dp).clip(CircleShape).background(if (typed.isBlank()) Glass.Chip else Glass.Text).clickable { send() }.pointerHoverIcon(PointerIcon.Hand),
            contentAlignment = Alignment.Center,
        ) {
            LIcon(LiveGlyphs.Send, "Send", Modifier.size(16.dp), tint = if (typed.isBlank()) Glass.Faint else Color(0xFF111114))
        }
    }
}

@Composable
private fun Footer(ui: LiveUi) {
    Row(Modifier.padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        LIcon(LiveGlyphs.Lock, null, Modifier.size(12.dp), tint = Glass.Faint)
        Spacer(Modifier.width(6.dp))
        LText(
            "Nothing of your screen or voice is kept · ${ui.shortcut} ends · Esc stops",
            color = Glass.Faint, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
        )
    }
}

/** Thickness of the frame around the screen while ATOM uses it, in points. */
const val FRAME_EDGE = 4

/** The tab at the top of the frame: its size in points. */
const val FRAME_TAB_W = 300
const val FRAME_TAB_H = 26

/**
 * The frame around the whole screen while ATOM uses the mouse and keyboard, so it is always clear who is in control,
 * with a tab at the top: "ATOM is using your computer · Esc stops". Drawn in a click-through window.
 */
@Composable
fun ControlFrame(shortcut: String, modifier: Modifier = Modifier, pulse: Boolean = true) {
    val glow = if (pulse) {
        val a by rememberInfiniteTransition(label = "frame").animateFloat(0.55f, 1f, infiniteRepeatable(tween(1200), RepeatMode.Reverse), label = "a")
        a
    } else 1f
    val density = LocalDensity.current.density
    Box(modifier.fillMaxSize()) {
        Canvas(Modifier.fillMaxSize()) {
            val e = FRAME_EDGE * density
            val brush = Brush.linearGradient(listOf(Color(0xFFFFC65C), Color(0xFFFF7A59), Color(0xFF8B5CF6), Color(0xFF3B8BFF)), Offset.Zero, Offset(size.width, size.height))
            drawRect(brush, alpha = glow, style = Stroke(width = e * 2))
        }
        Row(
            Modifier.align(Alignment.TopCenter).width(FRAME_TAB_W.dp).height(FRAME_TAB_H.dp)
                .clip(RoundedCornerShape(bottomStart = 14.dp, bottomEnd = 14.dp)).background(Glass.FillHigh),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center,
        ) {
            Box(Modifier.size(7.dp).clip(CircleShape).background(Glass.Warm.copy(alpha = glow)))
            Spacer(Modifier.width(8.dp))
            LText("ATOM is using your computer · Esc stops", color = Glass.Text, fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold)
        }
    }
}

/** The frame's painted parts in screen points (x, y, w, h): four edges and the tab. */
fun frameRects(sw: Int, sh: Int): List<IntArray> = listOf(
    intArrayOf(0, 0, sw, FRAME_EDGE), intArrayOf(0, sh - FRAME_EDGE, sw, FRAME_EDGE),
    intArrayOf(0, 0, FRAME_EDGE, sh), intArrayOf(sw - FRAME_EDGE, 0, FRAME_EDGE, sh),
    intArrayOf((sw - FRAME_TAB_W) / 2, 0, FRAME_TAB_W, FRAME_TAB_H),
)

/** The caption bubble's size in points. */
const val BUBBLE_W = 340
const val BUBBLE_H = 74

/** Room around the control for the ring, in points. */
const val RING_PAD = 8
const val RING_BAND = 10

/**
 * Guide mode's highlight over the whole screen: a glowing ring around the exact control (its inside stays clear and
 * click-through, so the user clicks the real thing), an arrow, and a bubble with the step number and one line.
 * Coordinates are screen points. [frozen] draws one still frame (pictures in tests).
 */
@Composable
fun GuideLayer(mark: GuideMark, screenW: Int, screenH: Int, modifier: Modifier = Modifier, frozen: Boolean = false) {
    val pulse = if (frozen) 0.5f else {
        val p by rememberInfiniteTransition(label = "ring").animateFloat(0f, 1f, infiniteRepeatable(tween(1100), RepeatMode.Reverse), label = "p")
        p
    }
    val place = GuideLayout.place(mark, BUBBLE_W, BUBBLE_H, screenW, screenH)
    val density = LocalDensity.current.density
    Box(modifier.fillMaxSize()) {
        Canvas(Modifier.fillMaxSize()) {
            fun d(v: Int) = v * density
            val left = d(mark.x - RING_PAD)
            val top = d(mark.y - RING_PAD)
            val w = d(mark.w + RING_PAD * 2)
            val h = d(mark.h + RING_PAD * 2)
            val r = CornerRadius(d(12), d(12))
            for (i in 3 downTo 1) {
                val grow = d(i * 2) + pulse * d(2)
                drawRoundRect(
                    Glass.Warm.copy(alpha = 0.16f / i + 0.08f * pulse), Offset(left - grow, top - grow), Size(w + grow * 2, h + grow * 2),
                    CornerRadius(r.x + grow, r.y + grow), style = Stroke(width = d(3)),
                )
            }
            drawRoundRect(Glass.Warm, Offset(left, top), Size(w, h), r, style = Stroke(width = d(3)))
            // The arrow from the bubble to the ring.
            val from = Offset(d(place.arrowFromX), d(place.arrowFromY))
            val to = Offset(d(place.arrowToX), d(if (place.below) place.arrowToY + RING_PAD else place.arrowToY - RING_PAD))
            drawLine(Glass.Warm, from, to, strokeWidth = d(3), cap = StrokeCap.Round)
            // The head points at the control: up when the bubble is below it, down when above.
            val back = if (place.below) d(10) else -d(10)
            val head = Path().apply {
                moveTo(to.x, to.y)
                lineTo(to.x - d(7), to.y + back)
                lineTo(to.x + d(7), to.y + back)
                close()
            }
            drawPath(head, Glass.Warm)
        }
        Row(
            Modifier.padding(start = place.bubbleX.dp, top = place.bubbleY.dp).width(BUBBLE_W.dp).height(BUBBLE_H.dp)
                .shadow(18.dp, Glass.Inner).clip(Glass.Inner).background(Glass.FillHigh).background(Glass.Sheen).border(1.dp, Glass.Edge, Glass.Inner)
                .padding(horizontal = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(Modifier.size(28.dp).clip(CircleShape).background(Glass.Warm), contentAlignment = Alignment.Center) {
                LText("${mark.step}", color = Color(0xFF3A2406), fontSize = 14.sp, fontWeight = FontWeight.Bold)
            }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                LText(mark.caption, color = Glass.Text, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                LText("Your turn · or say “just do it”", color = Glass.Faint, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

/**
 * The highlight's painted parts in screen points (x, y, w, h): the ring as four bands around the control (its
 * inside is left out, so the user clicks the real control and ATOM still sees it), the arrow and the bubble.
 */
fun guideRects(mark: GuideMark, sw: Int, sh: Int): List<IntArray> {
    val place = GuideLayout.place(mark, BUBBLE_W, BUBBLE_H, sw, sh)
    val o = RING_PAD + RING_BAND
    val x0 = mark.x - o
    val y0 = mark.y - o
    val w = mark.w + o * 2
    val h = mark.h + o * 2
    val band = RING_BAND + 2
    val arrowTop = minOf(place.arrowFromY, place.arrowToY)
    val arrowH = kotlin.math.abs(place.arrowFromY - place.arrowToY)
    return listOf(
        intArrayOf(x0, y0, w, band), intArrayOf(x0, y0 + h - band, w, band),
        intArrayOf(x0, y0, band, h), intArrayOf(x0 + w - band, y0, band, h),
        intArrayOf(place.arrowToX - 10, arrowTop, 20, arrowH),
        intArrayOf(place.bubbleX - 4, place.bubbleY - 4, BUBBLE_W + 8, BUBBLE_H + 8),
    )
}

/** Text in the overlay, drawn with the foundation alone so it looks the same whatever theme the window uses. */
@Composable
internal fun LText(
    text: String,
    color: Color,
    fontSize: TextUnit,
    modifier: Modifier = Modifier,
    fontWeight: FontWeight? = null,
    lineHeight: TextUnit = TextUnit.Unspecified,
    letterSpacing: TextUnit = TextUnit.Unspecified,
    maxLines: Int = Int.MAX_VALUE,
    softWrap: Boolean = true,
    overflow: TextOverflow = TextOverflow.Clip,
) {
    BasicText(
        text,
        modifier,
        // Lines a little apart, as the window's own text: the foundation's default sits them tight.
        style = TextStyle(
            fontFamily = BrandFonts.Inter, color = color, fontSize = fontSize, fontWeight = fontWeight, letterSpacing = letterSpacing,
            lineHeight = if (lineHeight == TextUnit.Unspecified) fontSize * 1.35f else lineHeight,
        ),
        overflow = overflow,
        softWrap = softWrap,
        maxLines = maxLines,
    )
}

/** A line glyph in one colour. */
@Composable
internal fun LIcon(icon: ImageVector, description: String?, modifier: Modifier = Modifier, tint: Color) {
    Image(icon, description, modifier, colorFilter = ColorFilter.tint(tint))
}
