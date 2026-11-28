package atom.overlay.run

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.VectorConverter
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathMeasure
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionOnScreen
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import atom.overlay.ui.EdgeGlowStyle
import atom.ui.feature.TapPointer
import kotlinx.coroutines.delay
import kotlin.math.roundToInt

/** How the pointer moves: the lead a tap waits for it, split into the move and the circle round the element. */
internal object PointerTiming {
    const val MOVE_MS = 260
    const val RING_MS = 300

    /** A tap waits this long for the pointer (move, circle, a beat). */
    const val LEAD_MS = 600L

    /** Under "Remove animations" the pointer just appears; a tap waits only long enough for it to be seen. */
    const val STILL_LEAD_MS = 180L

    /** It stays on the element this long after it got there, then fades. */
    const val HOLD_MS = 900L
    const val FADE_MS = 260
}

private val Emphasized = CubicBezierEasing(0.2f, 0f, 0f, 1f)

/**
 * The pointer: a small silver and cool-blue light (the edge glow's colours) that moves to the element ATOM is about to
 * tap, circles it, and shows one line on the step under way. Each aim animates once and then the layer is still: it
 * requests no frames between taps. Under "Remove animations" ([RunOverlays.pointerMotion] false) it only appears and
 * disappears.
 */
@Composable
internal fun TapPointerLayer() {
    val aim = RunOverlays.pointerAim ?: return
    val caption = RunOverlays.pointerCaption
    val motion = RunOverlays.pointerMotion
    var origin by remember { mutableStateOf(Offset.Zero) }
    var height by remember { mutableStateOf(1) }
    val pos = remember { Animatable(Offset.Unspecified, Offset.VectorConverter) }
    val ring = remember { Animatable(0f) }
    val alpha = remember { Animatable(0f) }
    LaunchedEffect(aim.seq, origin) {
        val target = Offset(aim.centerX - origin.x, aim.centerY - origin.y)
        if (!motion) {
            pos.snapTo(target)
            ring.snapTo(1f)
            alpha.snapTo(1f)
            if (RunOverlays.pointerSticky) return@LaunchedEffect
            delay(PointerTiming.LEAD_MS + PointerTiming.HOLD_MS)
            alpha.snapTo(0f)
            return@LaunchedEffect
        }
        ring.snapTo(0f)
        if (pos.value == Offset.Unspecified || alpha.value < 0.05f) {
            // First aim (or after it faded): it appears on the element instead of flying in from nowhere.
            pos.snapTo(target)
            alpha.animateTo(1f, tween(140))
        } else {
            alpha.snapTo(1f)
            pos.animateTo(target, tween(PointerTiming.MOVE_MS, easing = Emphasized))
        }
        ring.animateTo(1f, tween(PointerTiming.RING_MS, easing = LinearOutSlowInEasing))
        if (RunOverlays.pointerSticky) return@LaunchedEffect
        delay(PointerTiming.HOLD_MS)
        alpha.animateTo(0f, tween(PointerTiming.FADE_MS))
    }
    Box(
        Modifier
            .fillMaxSize()
            .onGloballyPositioned {
                origin = it.positionOnScreen()
                height = it.size.height.coerceAtLeast(1)
            }
            .graphicsLayer { this.alpha = alpha.value },
    ) {
        Canvas(Modifier.fillMaxSize()) {
            val d = density
            val p = pos.value.takeIf { it != Offset.Unspecified } ?: return@Canvas
            // The ring round the element: its bounds a little outset, drawn as one sweep that closes.
            val pad = 6f * d
            val l = aim.left - origin.x - pad
            val t = aim.top - origin.y - pad
            val r = aim.right - origin.x + pad
            val b = aim.bottom - origin.y + pad
            // A round ring for a square-ish element (a button, an icon), a rounded box round a row.
            val w = r - l
            val h = b - t
            val corner = if (kotlin.math.abs(w - h) < 0.4f * maxOf(w, h)) minOf(w, h) / 2f else minOf(h / 2f, 20f * d)
            val outline = Path().apply { addRoundRect(RoundRect(l, t, r, b, CornerRadius(corner))) }
            val sweep = ring.value
            if (sweep > 0f) {
                val measure = PathMeasure().apply { setPath(outline, false) }
                val part = Path()
                measure.getSegment(0f, measure.length * sweep, part, true)
                drawPath(part, EdgeGlowStyle.STEEL.copy(alpha = 0.55f), style = Stroke(6f * d, cap = StrokeCap.Round))
                drawPath(part, EdgeGlowStyle.CORE, style = Stroke(2f * d, cap = StrokeCap.Round))
            }
            // The light itself: a cool-blue halo, a keyline and an ice-white core.
            drawCircle(
                Brush.radialGradient(
                    listOf(EdgeGlowStyle.STEEL.copy(alpha = 0.6f), EdgeGlowStyle.STEEL.copy(alpha = 0f)),
                    center = p,
                    radius = 22f * d,
                ),
                radius = 22f * d,
                center = p,
            )
            drawCircle(EdgeGlowStyle.KEYLINE.copy(alpha = 0.7f), radius = 7.5f * d, center = p)
            drawCircle(EdgeGlowStyle.CORE, radius = 6f * d, center = p)
            drawCircle(Color.White, radius = 3f * d, center = p)
        }
        if (caption.isNotBlank()) {
            // One line under the element, or over it when the element sits low on the screen.
            val low = aim.centerY - origin.y > height * 0.62f
            Box(
                Modifier
                    .fillMaxWidth()
                    .offset { IntOffset(0, if (low) (aim.top - origin.y - 56.dp.toPx()).roundToInt() else (aim.bottom - origin.y + 14.dp.toPx()).roundToInt()) },
                contentAlignment = Alignment.TopCenter,
            ) {
                Text(
                    caption,
                    color = EdgeGlowStyle.CORE,
                    fontSize = 13.sp,
                    lineHeight = 17.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier
                        .widthIn(max = 320.dp)
                        .clip(RoundedCornerShape(50))
                        .background(Color(0xE6121820))
                        .padding(horizontal = 14.dp, vertical = 7.dp),
                )
            }
        }
    }
}
