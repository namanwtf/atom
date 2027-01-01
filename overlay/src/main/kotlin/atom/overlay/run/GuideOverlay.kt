package atom.overlay.run

import android.view.WindowManager.LayoutParams
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.positionOnScreen
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import atom.overlay.OverlayRuntime
import atom.overlay.window.OverlayWindow
import atom.overlay.window.Windows
import atom.ui.feature.GuideMarks
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/**
 * "Show me how" on the real screen: the rest of the screen dims a little, the element to tap next sits in a clear
 * spotlight with a warm ring that breathes, and a glass caption with the step's number says what to do. The window
 * never takes a touch: every tap goes to the app underneath, so the user taps the real element. Drawn only while a
 * step waits ([GuideMarks.mark]); under "Remove animations" the ring stands still.
 */
internal object GuideOverlay {
    private var window: OverlayWindow? = null
    private var started = false
    private val current = mutableStateOf<GuideMarks.Mark?>(null)

    fun start() {
        if (started) return
        started = true
        OverlayRuntime.scope.launch {
            GuideMarks.mark.collect { m ->
                current.value = m
                if (m == null) remove() else ensure()
            }
        }
    }

    private fun ensure() {
        if (window != null) return
        val slot = Windows.runOverlay() ?: return
        val params = OverlayWindow.params(slot.type, LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT, OverlayWindow.PASS_THROUGH).apply {
            alpha = OverlayWindow.MAX_PASS_THROUGH_ALPHA
            title = TITLE
        }
        val w = OverlayWindow(slot.context, params) { GuideLayer(current.value, animationsOn()) }
        if (w.show()) window = w
    }

    private fun remove() {
        window?.remove()
        window = null
    }

    private fun animationsOn(): Boolean = runCatching { android.animation.ValueAnimator.areAnimatorsEnabled() }.getOrDefault(true)

    const val TITLE = "AtomGuide"
}

/** Warm gold: apart from the cool blue of ATOM's own taps, so "you tap here" never looks like "ATOM taps here". */
private val Gold = Color(0xFFFFC043)
private val GoldDeep = Color(0xFFFF8A1F)
private val Glass = Color(0xD9161A22)
private val GlassEdge = Color(0x33FFFFFF)

@Composable
private fun GuideLayer(mark: GuideMarks.Mark?, motion: Boolean) {
    mark ?: return
    var origin by remember { mutableStateOf(Offset.Zero) }
    var height by remember { mutableIntStateOf(1) }
    val appear = remember { Animatable(0f) }
    LaunchedEffect(mark.seq) {
        if (motion) {
            appear.snapTo(0f)
            appear.animateTo(1f, tween(220))
        } else {
            appear.snapTo(1f)
        }
    }
    val pulse = if (motion) {
        val t = rememberInfiniteTransition(label = "guide")
        t.animateFloat(0f, 1f, infiniteRepeatable(tween(1_400, easing = LinearEasing), RepeatMode.Restart), label = "ring").value
    } else {
        0f
    }
    Box(
        Modifier
            .fillMaxSize()
            .onGloballyPositioned {
                origin = it.positionOnScreen()
                height = it.size.height.coerceAtLeast(1)
            }
            .graphicsLayer { alpha = appear.value },
    ) {
        if (mark.hasTarget) {
            Canvas(Modifier.fillMaxSize().graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }) {
                val d = density
                val pad = 8f * d
                // Kept on the screen: a full-width row gets its ring just inside the edges, not cut off by them.
                val edge = 4f * d
                val l = maxOf(mark.left - origin.x - pad, edge)
                val t = maxOf(mark.top - origin.y - pad, edge)
                val r = minOf(mark.right - origin.x + pad, size.width - edge)
                val b = minOf(mark.bottom - origin.y + pad, size.height - edge)
                val w = r - l
                val h = b - t
                val corner = if (kotlin.math.abs(w - h) < 0.4f * maxOf(w, h)) minOf(w, h) / 2f else minOf(h / 2f, 22f * d)
                // The dim, with the element left clear.
                drawRect(Color.Black.copy(alpha = 0.34f))
                drawRoundRect(Color.Black, Offset(l, t), Size(w, h), CornerRadius(corner), blendMode = BlendMode.Clear)
                // A ripple that leaves the ring and fades, then the ring itself: a soft glow and a bright line.
                if (motion) {
                    val grow = pulse * 14f * d
                    drawRoundRect(
                        Gold.copy(alpha = 0.55f * (1f - pulse)),
                        Offset(l - grow, t - grow),
                        Size(w + 2 * grow, h + 2 * grow),
                        CornerRadius(corner + grow),
                        style = Stroke(3f * d),
                    )
                }
                drawRoundRect(GoldDeep.copy(alpha = 0.35f), Offset(l - 3f * d, t - 3f * d), Size(w + 6f * d, h + 6f * d), CornerRadius(corner + 3f * d), style = Stroke(6f * d))
                drawRoundRect(Gold, Offset(l, t), Size(w, h), CornerRadius(corner), style = Stroke(2.5f * d))
            }
        }
        // The caption: under the element, or over it when the element sits low; at the bottom when nothing is ringed.
        val low = mark.hasTarget && mark.centerY - origin.y > height * 0.62f
        var captionHeight by remember { mutableIntStateOf(0) }
        Column(
            Modifier
                .fillMaxWidth()
                .onSizeChanged { captionHeight = it.height }
                .let { m ->
                    when {
                        !mark.hasTarget -> m.align(Alignment.BottomCenter).padding(bottom = 120.dp)
                        low -> m.offset { IntOffset(0, (mark.top - origin.y - 10.dp.toPx() - captionHeight).roundToInt()) }
                        else -> m.offset { IntOffset(0, (mark.bottom - origin.y + 10.dp.toPx()).roundToInt()) }
                    }
                },
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            if (mark.hasTarget && !low) Pointer(mark.centerX - origin.x, up = true)
            Caption(mark)
            if (mark.hasTarget && low) Pointer(mark.centerX - origin.x, up = false)
        }
    }
}

/** A small glass tip from the caption towards the element at [x]. */
@Composable
private fun Pointer(x: Float, up: Boolean) {
    Canvas(Modifier.fillMaxWidth().height(12.dp)) {
        val px = x.coerceIn(28f * density, size.width - 28f * density)
        val tip = Path().apply {
            if (up) {
                moveTo(px - 9f * density, size.height)
                lineTo(px + 9f * density, size.height)
                lineTo(px, 0f)
            } else {
                moveTo(px - 9f * density, 0f)
                lineTo(px + 9f * density, 0f)
                lineTo(px, size.height)
            }
            close()
        }
        drawPath(tip, Glass)
    }
}

/** The step's number in a gold dot, and what to do, on glass. */
@Composable
private fun Caption(mark: GuideMarks.Mark) {
    Row(
        Modifier
            .padding(horizontal = 20.dp)
            .widthIn(max = 340.dp)
            .clip(RoundedCornerShape(22.dp))
            .background(Glass)
            .border(1.dp, GlassEdge, RoundedCornerShape(22.dp))
            .padding(start = 8.dp, end = 16.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Box(Modifier.size(28.dp).clip(CircleShape).background(Gold), contentAlignment = Alignment.Center) {
            Text(mark.step.toString(), color = Color(0xFF2A1A00), fontSize = 14.sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center)
        }
        Text(
            mark.caption,
            color = Color.White,
            fontSize = 15.sp,
            lineHeight = 20.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 3,
        )
    }
}
