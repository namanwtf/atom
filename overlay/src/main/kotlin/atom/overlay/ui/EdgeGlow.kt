package atom.overlay.ui

import android.graphics.BlurMaskFilter
import android.graphics.ComposeShader
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.RadialGradient
import android.graphics.Shader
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
import kotlin.math.PI
import kotlin.math.floor
import kotlin.math.sin

/**
 * ATOM's one light around the screen: the run glow while the agent operates the phone, the "Hey ATOM" overlay and the
 * assistant's entry all draw it from here, so they look the same and hand over to each other without a seam.
 *
 * A thin bright rim in flowing colour (cyan, blue, violet, pink, amber) hugging the display's rounded corners, with
 * a soft blurred bloom spilling inward. The voice swells the bloom; the "Hey ATOM" overlay turns the colours while it
 * listens. The bloom is one real blur, not stacked bands, so it has no visible steps.
 *
 * While the user talks to ATOM the light is immersive: a deep aura floods in from every edge, thicker in places that
 * drift round the screen against the colours, and a soft glow rises from the bottom behind the panel. The run glow
 * (the agent working the phone) leaves it out, so the app the agent reads stays clear.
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

    /** The immersive aura: width (half of it falls off-screen), the voice's extra width, and its blur, in dp. */
    const val AURA_DP = 120f
    const val AURA_VOICE_DP = 90f
    const val AURA_BLUR_DP = 44f

    /** How thin the aura gets between its thick places (alpha 0..1 round the edge). */
    const val AURA_THIN = 0.3f

    /** The glow rising from the bottom: its radius as a share of the screen width, and its strength. */
    const val RISE_RADIUS = 0.62f
    const val RISE_ALPHA = 0.5f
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
 * whole turn looks the same); [paused] draws the still amber line instead. [immersive] (0..1) adds the deep aura and
 * the glow from the bottom, for while the user talks to ATOM.
 */
internal fun DrawScope.drawEdgeGlow(
    cornerPx: Float?,
    strength: Float = 1f,
    voice: Float = 0f,
    turn: Float = 0f,
    paused: Boolean = false,
    immersive: Float = 0f,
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
    val deep = (immersive.coerceIn(0f, 1f) * full).coerceIn(0f, 1f)
    drawIntoCanvas { canvas ->
        val native = canvas.nativeCanvas
        if (deep > 0.002f) {
            val spin = turn - floor(turn)
            rise(native, spin, v, deep * (1f + 0.4f * lift))
            val aura = (EdgeGlowStyle.AURA_DP + EdgeGlowStyle.AURA_VOICE_DP * v + 30f * lift) * d
            val paint = glowPaint(colours, cx, cy, angle, aura, EdgeGlowStyle.AURA_BLUR_DP * d, (0.8f + 0.2f * v) * deep)
            // Thick and thin places drift round the edge against the colours: the light seems to breathe and flow.
            paint.shader = ComposeShader(paint.shader, auraMask(cx, cy, -360f * spin + 40f), PorterDuff.Mode.DST_IN)
            native.drawRoundRect(0f, 0f, size.width, size.height, radius, radius, paint)
        }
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

/** White with alpha rising and falling three times round the edge: where the aura is thick and where it is thin. */
private fun auraMask(cx: Float, cy: Float, angle: Float): Shader {
    val thin = EdgeGlowStyle.AURA_THIN
    val alphas = floatArrayOf(1f, thin, 0.85f, thin + 0.1f, 1f, thin, 1f)
    val colours = IntArray(alphas.size) { android.graphics.Color.argb((alphas[it] * 255).toInt(), 255, 255, 255) }
    return SweepGradient(cx, cy, colours, null).apply { setLocalMatrix(Matrix().apply { setRotate(angle, cx, cy) }) }
}

/**
 * The glow rising from the bottom edge behind the panel: three soft pools of colour (cyan, violet, pink) drifting side
 * to side as the colours turn, and growing with the voice. [spin] is the turn's fraction (0..1).
 */
private fun DrawScope.rise(native: android.graphics.Canvas, spin: Float, voice: Float, alpha: Float) {
    val w = size.width
    val r = w * EdgeGlowStyle.RISE_RADIUS * (1f + 0.3f * voice)
    val picks = intArrayOf(0, 2, 4)
    for ((i, pick) in picks.withIndex()) {
        val phase = 2f * PI.toFloat() * (spin + i / 3f)
        val x = w * (0.5f + 0.32f * sin(phase))
        val y = size.height + r * 0.25f
        val colour = EdgeGlowStyle.SPECTRUM[pick]
        val a = (EdgeGlowStyle.RISE_ALPHA * alpha).coerceIn(0f, 1f)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = RadialGradient(
                x, y, r,
                intArrayOf(colour.copy(alpha = a).toArgb(), colour.copy(alpha = a * 0.45f).toArgb(), colour.copy(alpha = 0f).toArgb()),
                floatArrayOf(0f, 0.5f, 1f),
                Shader.TileMode.CLAMP,
            )
        }
        native.drawCircle(x, y, r, paint)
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
