package atom.ui.components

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
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import kotlin.math.sqrt

/** What the pixel Lumen is doing. */
enum class PalMood { Listening, Talking, Working, Done, NeedsYou, Asleep, Muted }

/**
 * Lumen as a small pixel sprite (a 20×20 grid drawn in code, no image files): a little sun with a face that
 * listens, talks, works, cheers when done, waves for the user's attention, and dozes. Used as Live mode's
 * on-screen companion.
 */
@Composable
fun PixelLumen(mood: PalMood, modifier: Modifier = Modifier, level: Float = 0f, description: String? = null) {
    val t by rememberInfiniteTransition(label = "pal").animateFloat(
        initialValue = 0f,
        targetValue = LOOP_MS,
        animationSpec = infiniteRepeatable(tween(LOOP_MS.toInt(), easing = LinearEasing)),
        label = "t",
    )
    val semantics = if (description != null) Modifier.semantics { contentDescription = description } else Modifier
    Canvas(modifier.aspectRatio(1f).then(semantics)) { drawPal(mood, t, level) }
}

private const val LOOP_MS = 4_800f
private const val GRID = 20

private val Cream = Color(0xFFFFF6DC)
private val Warm = Color(0xFFFFE09A)
private val Rim = Color(0xFFF7B451)
private val Ray = Color(0xFFFFC65C)
private val Ink = Color(0xFF6B3F14)
private val Blush = Color(0xFFF7A6A0)
private val Alert = Color(0xFFE5533D)
private val Sleepy = Color(0xFF9DB4E0)

/** One frame of the sprite at time [t] (ms within the loop). Pure drawing: the same mood and time give the same frame. */
internal fun DrawScope.drawPal(mood: PalMood, t: Float, level: Float = 0f) {
    val cell = size.minDimension / GRID
    val step = (t / 150f).toInt() // a "pixel animation" tick, 150 ms
    val bob = when (mood) {
        PalMood.Listening -> if ((t / 800f).toInt() % 2 == 0) 0 else 1
        PalMood.Talking -> if (step % 2 == 0) 0 else 1
        PalMood.Done -> if ((t / 300f).toInt() % 2 == 0) -1 else 0
        PalMood.NeedsYou -> if ((t / 400f).toInt() % 2 == 0) 0 else -1
        PalMood.Asleep -> if ((t / 1_600f).toInt() % 2 == 0) 0 else 1
        PalMood.Working, PalMood.Muted -> 0
    }

    fun px(x: Int, y: Int, c: Color, alpha: Float = 1f) {
        if (x !in 0 until GRID || y !in 0 until GRID) return
        drawRect(c.copy(alpha = c.alpha * alpha), Offset(x * cell, y * cell), Size(cell + 0.6f, cell + 0.6f))
    }

    // Soft glow behind the sprite.
    val glow = when (mood) {
        PalMood.Asleep, PalMood.Muted -> 0.18f
        // Brighter as the user speaks, so they can see they are heard.
        PalMood.Listening -> 0.28f + 0.08f * (if ((t / 800f).toInt() % 2 == 0) 1f else 0f) + 0.4f * level.coerceIn(0f, 1f)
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
            PalMood.Working -> if (i == step % 8 || i == (step + 4) % 8) 1f else 0.25f
            PalMood.Asleep, PalMood.Muted -> 0.15f
            PalMood.Listening -> 0.55f + 0.45f * level.coerceIn(0f, 1f)
            PalMood.Talking -> if ((i + step) % 2 == 0) 0.9f else 0.5f
            PalMood.Done -> if (step % 2 == 0) 1f else 0.6f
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
    px(5, 12 + bob, Blush, if (mood == PalMood.Asleep) 0.5f else 0.85f)
    px(14, 12 + bob, Blush, if (mood == PalMood.Asleep) 0.5f else 0.85f)

    // Eyes.
    val blink = mood == PalMood.Listening && (t % 2_400f) in 2_250f..2_400f
    when {
        mood == PalMood.Asleep || blink -> listOf(6, 7, 8, 11, 12, 13).forEach { px(it, 10 + bob, Ink) }
        mood == PalMood.Talking || mood == PalMood.Done -> {
            listOf(6 to 10, 7 to 9, 8 to 10, 11 to 10, 12 to 9, 13 to 10).forEach { (x, y) -> px(x, y + bob, Ink) }
        }
        mood == PalMood.Working -> {
            val look = when ((t / 600f).toInt() % 4) { 0 -> -1; 2 -> 1; else -> 0 }
            listOf(7 + look, 12 + look).forEach { x -> px(x, 9, Ink); px(x, 10, Ink) }
        }
        else -> listOf(7, 12).forEach { x -> px(x, 9 + bob, Ink); px(x, 10 + bob, Ink) }
    }

    // Mouth.
    when (mood) {
        PalMood.Talking -> {
            px(9, 13 + bob, Ink); px(10, 13 + bob, Ink)
            if (step % 3 != 2) { px(9, 14 + bob, Ink); px(10, 14 + bob, Ink) }
        }
        PalMood.Done -> listOf(8 to 13, 9 to 14, 10 to 14, 11 to 13).forEach { (x, y) -> px(x, y + bob, Ink) }
        PalMood.NeedsYou -> { px(9, 13 + bob, Ink); px(10, 13 + bob, Ink); px(9, 14 + bob, Ink); px(10, 14 + bob, Ink) }
        PalMood.Asleep -> px(10, 13 + bob, Ink, 0.7f)
        // Zipped: a line with stitches, "not listening".
        PalMood.Muted -> {
            listOf(8, 9, 10, 11).forEach { px(it, 13, Ink) }
            px(8, 12, Ink, 0.6f); px(10, 12, Ink, 0.6f); px(9, 14, Ink, 0.6f); px(11, 14, Ink, 0.6f)
        }
        else -> { px(9, 13 + bob, Ink); px(10, 13 + bob, Ink) }
    }

    // Extras: "!" for attention, floating "z" while asleep, a sparkle when done.
    when (mood) {
        PalMood.NeedsYou -> if ((t / 400f).toInt() % 2 == 0) {
            listOf(17 to 0, 17 to 1, 17 to 2).forEach { (x, y) -> px(x, y, Alert) }
            px(17, 4, Alert)
        }
        PalMood.Asleep -> {
            val rise = ((t % 2_400f) / 800f).toInt() // 0, 1, 2: drifts up, then starts again
            listOf(14 to 0, 15 to 0, 16 to 0, 17 to 0, 16 to 1, 15 to 2, 14 to 3, 15 to 3, 16 to 3, 17 to 3).forEach { (x, y) ->
                px(x, y + 1 - rise, Sleepy, 1f - rise * 0.3f)
            }
        }
        PalMood.Done -> if (step % 4 < 2) {
            px(17, 2, Ray); px(16, 3, Ray); px(18, 3, Ray); px(17, 4, Ray); px(17, 3, Cream)
        }
        else -> Unit
    }
}
