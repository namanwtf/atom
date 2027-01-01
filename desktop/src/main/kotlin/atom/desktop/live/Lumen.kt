package atom.desktop.live

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import kotlin.math.sqrt

/** What Lumen, ATOM's little pixel sun, is doing on the Live pill: the same moods as on the phone's Live. */
enum class LumenMood { Listening, Talking, Working, Done, NeedsYou, Asleep, Muted }

/** The mood for what Live is doing now. */
fun lumenMood(ui: LiveUi): LumenMood = when {
    !ui.on -> LumenMood.Done
    ui.question != null -> LumenMood.NeedsYou
    ui.muted && ui.phase == LivePhase.Ready -> LumenMood.Muted
    ui.phase == LivePhase.Guiding -> LumenMood.NeedsYou
    ui.phase == LivePhase.Thinking || ui.phase == LivePhase.Acting -> LumenMood.Working
    ui.phase == LivePhase.Speaking -> LumenMood.Talking
    else -> LumenMood.Listening
}

/**
 * Lumen as a 20 × 20 pixel sprite drawn in code, the computer's copy of the phone's Live companion, so ATOM looks the
 * same on both. [frozenAt] draws one fixed moment (pictures in tests); otherwise it animates.
 */
@Composable
fun DesktopLumen(mood: LumenMood, modifier: Modifier = Modifier, level: Float = 0f, frozenAt: Float? = null) {
    if (frozenAt != null) {
        Canvas(modifier.aspectRatio(1f)) { drawLumen(mood, frozenAt, level) }
        return
    }
    val t by rememberInfiniteTransition(label = "lumen").animateFloat(
        initialValue = 0f,
        targetValue = LOOP_MS,
        animationSpec = infiniteRepeatable(tween(LOOP_MS.toInt(), easing = LinearEasing)),
        label = "t",
    )
    Canvas(modifier.aspectRatio(1f)) { drawLumen(mood, t, level) }
}

private const val LOOP_MS = 4_800f
private const val GRID = 20

private val Cream = Color(0xFFFFF6DC)
private val Warm = Color(0xFFFFE09A)
private val Rim = Color(0xFFF7B451)
private val Ray = Color(0xFFFFC65C)
private val Face = Color(0xFF6B3F14)
private val Blush = Color(0xFFF7A6A0)
private val Alert = Color(0xFFE5533D)
private val Sleepy = Color(0xFF9DB4E0)

/** One frame of the sprite at time [t] (ms within the loop). Pure drawing: the same mood and time give the same frame. */
internal fun DrawScope.drawLumen(mood: LumenMood, t: Float, level: Float = 0f) {
    val cell = size.minDimension / GRID
    val step = (t / 150f).toInt() // a "pixel animation" tick, 150 ms
    val bob = when (mood) {
        LumenMood.Listening -> if ((t / 800f).toInt() % 2 == 0) 0 else 1
        LumenMood.Talking -> if (step % 2 == 0) 0 else 1
        LumenMood.Done -> if ((t / 300f).toInt() % 2 == 0) -1 else 0
        LumenMood.NeedsYou -> if ((t / 400f).toInt() % 2 == 0) 0 else -1
        LumenMood.Asleep -> if ((t / 1_600f).toInt() % 2 == 0) 0 else 1
        LumenMood.Working, LumenMood.Muted -> 0
    }

    fun px(x: Int, y: Int, c: Color, alpha: Float = 1f) {
        if (x !in 0 until GRID || y !in 0 until GRID) return
        drawRect(c.copy(alpha = c.alpha * alpha), Offset(x * cell, y * cell), Size(cell + 0.6f, cell + 0.6f))
    }

    // Soft glow behind the sprite.
    val glow = when (mood) {
        LumenMood.Asleep, LumenMood.Muted -> 0.18f
        // Brighter as the user speaks, so they can see they are heard.
        LumenMood.Listening -> 0.28f + 0.08f * (if ((t / 800f).toInt() % 2 == 0) 1f else 0f) + 0.4f * level.coerceIn(0f, 1f)
        else -> 0.38f
    }
    drawCircle(
        Brush.radialGradient(listOf(Ray.copy(alpha = glow), Color.Transparent), center = Offset(10f * cell, 11f * cell), radius = 10f * cell),
        radius = 10f * cell,
        center = Offset(10f * cell, 11f * cell),
    )

    // Rays: all on and pulsing while listening, one bright pair going round while working, dim while asleep.
    val rays = listOf(
        listOf(9 to 3, 10 to 3), listOf(15 to 5), listOf(17 to 10, 17 to 11), listOf(15 to 16),
        listOf(9 to 18, 10 to 18), listOf(4 to 16), listOf(2 to 10, 2 to 11), listOf(4 to 5),
    )
    rays.forEachIndexed { i, ray ->
        val a = when (mood) {
            LumenMood.Working -> if (i == step % 8 || i == (step + 4) % 8) 1f else 0.25f
            LumenMood.Asleep, LumenMood.Muted -> 0.15f
            LumenMood.Listening -> 0.55f + 0.45f * level.coerceIn(0f, 1f)
            LumenMood.Talking -> if ((i + step) % 2 == 0) 0.9f else 0.5f
            LumenMood.Done -> if (step % 2 == 0) 1f else 0.6f
            else -> 0.75f
        }
        ray.forEach { (x, y) -> px(x, y + bob, Ray, a) }
    }

    // Body: a round sun, warm in the middle.
    for (y in 0 until GRID) for (x in 0 until GRID) {
        val dx = x + 0.5f - 10f
        val dy = y + 0.5f - 11f
        val d = sqrt(dx * dx + dy * dy)
        if (d <= 6.3f) px(x, y + bob, if (d < 3.4f) Cream else if (d < 5.3f) Warm else Rim)
    }

    // Cheeks.
    px(5, 12 + bob, Blush, if (mood == LumenMood.Asleep) 0.5f else 0.85f)
    px(14, 12 + bob, Blush, if (mood == LumenMood.Asleep) 0.5f else 0.85f)

    // Eyes.
    val blink = mood == LumenMood.Listening && (t % 2_400f) in 2_250f..2_400f
    when {
        mood == LumenMood.Asleep || blink -> listOf(6, 7, 8, 11, 12, 13).forEach { px(it, 10 + bob, Face) }
        mood == LumenMood.Talking || mood == LumenMood.Done -> {
            listOf(6 to 10, 7 to 9, 8 to 10, 11 to 10, 12 to 9, 13 to 10).forEach { (x, y) -> px(x, y + bob, Face) }
        }
        mood == LumenMood.Working -> {
            val look = when ((t / 600f).toInt() % 4) { 0 -> -1; 2 -> 1; else -> 0 }
            listOf(7 + look, 12 + look).forEach { x -> px(x, 9, Face); px(x, 10, Face) }
        }
        else -> listOf(7, 12).forEach { x -> px(x, 9 + bob, Face); px(x, 10 + bob, Face) }
    }

    // Mouth.
    when (mood) {
        LumenMood.Talking -> {
            px(9, 13 + bob, Face); px(10, 13 + bob, Face)
            if (step % 3 != 2) { px(9, 14 + bob, Face); px(10, 14 + bob, Face) }
        }
        LumenMood.Done -> listOf(8 to 13, 9 to 14, 10 to 14, 11 to 13).forEach { (x, y) -> px(x, y + bob, Face) }
        LumenMood.NeedsYou -> { px(9, 13 + bob, Face); px(10, 13 + bob, Face); px(9, 14 + bob, Face); px(10, 14 + bob, Face) }
        LumenMood.Asleep -> px(10, 13 + bob, Face, 0.7f)
        // Zipped: a line with stitches, "not listening".
        LumenMood.Muted -> {
            listOf(8, 9, 10, 11).forEach { px(it, 13, Face) }
            px(8, 12, Face, 0.6f); px(10, 12, Face, 0.6f); px(9, 14, Face, 0.6f); px(11, 14, Face, 0.6f)
        }
        else -> { px(9, 13 + bob, Face); px(10, 13 + bob, Face) }
    }

    // Extras: "!" for attention, floating "z" while asleep, a sparkle when done.
    when (mood) {
        LumenMood.NeedsYou -> if ((t / 400f).toInt() % 2 == 0) {
            listOf(17 to 0, 17 to 1, 17 to 2).forEach { (x, y) -> px(x, y, Alert) }
            px(17, 4, Alert)
        }
        LumenMood.Asleep -> {
            val rise = ((t % 2_400f) / 800f).toInt() // 0, 1, 2: drifts up, then starts again
            listOf(14 to 0, 15 to 0, 16 to 0, 17 to 0, 16 to 1, 15 to 2, 14 to 3, 15 to 3, 16 to 3, 17 to 3).forEach { (x, y) ->
                px(x, y + 1 - rise, Sleepy, 1f - rise * 0.3f)
            }
        }
        LumenMood.Done -> if (step % 4 < 2) {
            px(17, 2, Ray); px(16, 3, Ray); px(18, 3, Ray); px(17, 4, Ray); px(17, 3, Cream)
        }
        else -> Unit
    }
}
