package atom.overlay.ui

import android.graphics.BlurMaskFilter
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.SweepGradient
import android.os.Build
import android.view.RoundedCorner
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalView
import kotlin.math.floor

/**
 * ATOM's one light around the screen: the run glow while the agent operates the phone, the "Hey ATOM" overlay and the
 * assistant's entry all draw it from here, so they look the same and hand over to each other without a seam.
 *
 * A thin bright rim in flowing colour (cyan, blue, violet, pink, amber) hugging the display's rounded corners, with
 * a soft blurred bloom spilling inward. The voice swells the bloom; the "Hey ATOM" overlay turns the colours while it
 * listens. The bloom is one real blur, not stacked bands, so it has no visible steps.
 */
internal object EdgeGlowStyle {
    /** Cool blue, for the tap pointer and other small marks. */
    val STEEL = Color(0xFF4F86D9)
    val ICE = Color(0xFFCFE3FF)
    val SILVER = Color(0xFFC4CDD7)

    /** Near-white with a touch of ice blue: the tap pointer's core. */
    val CORE = Color(0xFFDCEBFF)

    /** A deep blue edge for small marks drawn over white. */
    val KEYLINE = Color(0xFF1C3A66)
    val PAUSED = Color(0xFFFF9F0A)

    /** The light's colours round the edge, closing on the first. */
    val SPECTRUM = listOf(
        Color(0xFF3CD7FF),
        Color(0xFF3D7BFF),
        Color(0xFF8B5CFF),
        Color(0xFFE355F0),
        Color(0xFFFF5C8A),
        Color(0xFFFFA23D),
        Color(0xFF3CD7FF),
    )

    /** The same colours for effects that draw their own shapes (the assistant's entry, the voice wave). */
    val PALETTE = SPECTRUM

    /**
     * The working strength: the light while a run operates the phone (the run glow) and "Hey ATOM" at rest. Listening
     * is 1, the strongest.
     */
    const val WORKING = 0.68f

    /** The same light as a short band (the assistant's entry): bloom to core, width in dp and alpha. */
    val BAND = listOf(21f to 0.14f, 11f to 0.3f, 2.5f to 0.95f)
    const val FALLBACK_CORNER_DP = 28f

    /** The layers, widths and blur in dp at the screen edge (half of each width falls off-screen). */
    const val BLOOM_DP = 34f
    const val BLOOM_VOICE_DP = 30f
    const val BLOOM_BLUR_DP = 26f
    const val GLOW_DP = 12f
    const val GLOW_VOICE_DP = 10f
    const val GLOW_BLUR_DP = 7f
    const val RIM_DP = 3f

    /** How far the rim's colours are lifted towards white, so the thin line reads as light. */
    const val RIM_WHITEN = 0.35f
}

/** The display's corner radius in px (null where Android does not say). */
@Composable
internal fun rememberDisplayCorner(): Float? {
    val view = LocalView.current
    return remember(view) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            view.rootWindowInsets?.getRoundedCorner(RoundedCorner.POSITION_TOP_LEFT)?.radius?.toFloat()
        } else {
            null
        }
    }
}

/**
 * Draws the light along the display outline. [strength] scales it (1 is full; above 1 brightens and widens a little,
 * for a pulse), [voice] (0..1) swells the bloom with the user's voice, [turn] turns the colours round the edge (a
 * whole turn looks the same); [paused] draws the still amber line instead.
 */
internal fun DrawScope.drawEdgeGlow(
    cornerPx: Float?,
    strength: Float = 1f,
    voice: Float = 0f,
    turn: Float = 0f,
    paused: Boolean = false,
) {
    if (strength <= 0.002f) return
    val d = density
    val radius = cornerPx ?: (EdgeGlowStyle.FALLBACK_CORNER_DP * d)
    if (paused) {
        ring(SolidColor(EdgeGlowStyle.PAUSED.copy(alpha = 0.55f)), 3f * d, 1f, 1.5f * d, radius)
        return
    }
    val full = strength.coerceIn(0f, 1f)
    val lift = (strength - 1f).coerceAtLeast(0f)
    val v = voice.coerceIn(0f, 1f)
    val angle = 360f * (turn - floor(turn))
    val cx = size.width / 2f
    val cy = size.height / 2f
    val colours = spectrum(0f)
    val rimColours = spectrum(EdgeGlowStyle.RIM_WHITEN)
    drawIntoCanvas { canvas ->
        val native = canvas.nativeCanvas
        val bloom = (EdgeGlowStyle.BLOOM_DP + EdgeGlowStyle.BLOOM_VOICE_DP * v + 14f * lift) * d
        native.drawRoundRect(
            0f, 0f, size.width, size.height, radius, radius,
            glowPaint(colours, cx, cy, angle, bloom, EdgeGlowStyle.BLOOM_BLUR_DP * d, (0.5f + 0.3f * v + 0.2f * lift) * full),
        )
        val glow = (EdgeGlowStyle.GLOW_DP + EdgeGlowStyle.GLOW_VOICE_DP * v + 6f * lift) * d
        native.drawRoundRect(
            0f, 0f, size.width, size.height, radius, radius,
            glowPaint(colours, cx, cy, angle, glow, EdgeGlowStyle.GLOW_BLUR_DP * d, (0.8f + 0.2f * v) * full),
        )
        val rim = (EdgeGlowStyle.RIM_DP + 1f * v) * d
        val i = rim / 2f
        val r = (radius - i).coerceAtLeast(0f)
        native.drawRoundRect(
            i, i, size.width - i, size.height - i, r, r,
            glowPaint(rimColours, cx, cy, angle, rim, 0f, 0.7f + 0.3f * full),
        )
    }
}

/** The spectrum as ARGB ints, each colour lifted [whiten] of the way to white. */
private fun spectrum(whiten: Float): IntArray =
    IntArray(EdgeGlowStyle.SPECTRUM.size) { lerp(EdgeGlowStyle.SPECTRUM[it], Color.White, whiten).toArgb() }

/** A stroke paint in the turning colours, blurred by [blur] px when it is above zero. */
private fun glowPaint(colours: IntArray, cx: Float, cy: Float, angle: Float, width: Float, blur: Float, alpha: Float): Paint =
    Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = width
        shader = SweepGradient(cx, cy, colours, null).apply { setLocalMatrix(Matrix().apply { setRotate(angle, cx, cy) }) }
        if (blur > 0f) maskFilter = BlurMaskFilter(blur, BlurMaskFilter.Blur.NORMAL)
        this.alpha = (alpha.coerceIn(0f, 1f) * 255).toInt()
    }

/** A stroke following the display outline, [inset] px in from the edge. */
private fun DrawScope.ring(brush: Brush, width: Float, alpha: Float, inset: Float, radius: Float) {
    if (width <= 0f || alpha <= 0f) return
    val i = inset + width / 2f
    drawRoundRect(
        brush,
        topLeft = Offset(i, i),
        size = Size(size.width - i * 2, size.height - i * 2),
        cornerRadius = CornerRadius((radius - i).coerceAtLeast(0f)),
        alpha = alpha,
        style = Stroke(width),
    )
}
