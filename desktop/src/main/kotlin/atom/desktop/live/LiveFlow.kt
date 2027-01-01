package atom.desktop.live

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * One piece of work at a time, and a new one cancels the old: a new thing said or typed, Stop or Esc ends the step
 * under way at its next suspension point (the model's stream, a settle wait, the wait for a click), which is a
 * fraction of a second, and the new work starts only once the old has let go, so two never act at once.
 */
class TurnRunner(private val scope: CoroutineScope) {
    @Volatile
    private var job: Job? = null

    @Volatile
    var generation: Int = 0
        private set

    /** Whether a piece of work is under way. */
    val busy: Boolean get() = job?.isActive == true

    /** Cancels the work under way, if any, and starts [block] once it has stopped. Returns the new work's number. */
    @Synchronized
    fun start(block: suspend (Int) -> Unit): Int {
        val previous = job
        val n = ++generation
        // Cancelled now, not when the new work gets a thread: the old step stops at once.
        previous?.cancel()
        job = scope.launch {
            previous?.join()
            block(n)
        }
        return n
    }

    /** Cancels the work under way; true when there was some. */
    @Synchronized
    fun cancel(): Boolean {
        val j = job ?: return false
        job = null
        generation++
        val was = j.isActive
        j.cancel()
        return was
    }

    /** Whether [n] is still the newest work (older work must not change what the pill shows). */
    fun current(n: Int): Boolean = n == generation
}

/** What happened after a highlight went up in guide mode. */
sealed interface GuideEvent {
    /** The user clicked at [x], [y] (screen points). */
    data class Click(val x: Int, val y: Int) : GuideEvent

    /** The screen changed a lot while no click was seen (the user may have used the keyboard). */
    data object ScreenChanged : GuideEvent

    /** The user pressed "Done" on the pill. */
    data object Done : GuideEvent

    /** Nothing happened for a while. */
    data class Quiet(val seconds: Int) : GuideEvent
}

/**
 * Guide mode's steps: each highlight gets the next number, and what the user did after it becomes the line the model
 * reads before it shows the next step. A click on the control (or just around it) counts; a click elsewhere is told
 * to the model with where it was, so it can look again. Pure.
 */
class GuideSteps {
    var step: Int = 0
        private set

    /** The highlight for the next step, at [x], [y], [w] × [h] in screen points. */
    fun mark(x: Int, y: Int, w: Int, h: Int, caption: String): GuideMark {
        step++
        val cw = w.coerceAtLeast(MIN_SIDE)
        val ch = h.coerceAtLeast(MIN_SIDE)
        return GuideMark(x - (cw - w) / 2, y - (ch - h) / 2, cw, ch, caption.trim().ifEmpty { "Click here" }.take(MAX_CAPTION), step)
    }

    /** Whether [event] ends the wait for [mark]: a click on it, Done, or a changed screen. A click elsewhere does too. */
    fun ends(event: GuideEvent): Boolean = event !is GuideEvent.Quiet || event.seconds >= QUIET_S

    /** The result the model reads for [mark] after [event]; [toPicture] turns screen points into picture pixels. */
    fun outcome(mark: GuideMark, event: GuideEvent, toPicture: (Int, Int) -> Pair<Int, Int> = { x, y -> x to y }): String = when (event) {
        is GuideEvent.Click -> if (mark.contains(event.x, event.y, SLACK)) {
            "Step ${mark.step}: the user clicked it. Look at the new screen: show the next step with computer_point, or say in one sentence that it is done."
        } else {
            val (px, py) = toPicture(event.x, event.y)
            "Step ${mark.step}: the user clicked somewhere else, at $px, $py in the picture, not on the highlight. Look at the new screen and show the step again, or the next one if that click did it."
        }
        GuideEvent.Done -> "Step ${mark.step}: the user says they did it. Look at the new screen and show the next step, or say it is done."
        GuideEvent.ScreenChanged -> "Step ${mark.step}: the screen changed; the user probably did it another way. Look at the new screen and show the next step, or say it is done."
        is GuideEvent.Quiet -> "Step ${mark.step}: the user has not clicked it after ${event.seconds} seconds. Ask in a few words whether they see it; do not show a new step unless the screen changed."
    }

    companion object {
        /** Points around the control that still count as a click on it. */
        const val SLACK = 14
        const val MIN_SIDE = 24
        const val MAX_CAPTION = 80

        /** How long a highlight waits before the model hears that nothing happened. */
        const val QUIET_S = 60
    }
}

/** Where the caption bubble and its arrow go around a highlight. */
data class GuidePlacement(val bubbleX: Int, val bubbleY: Int, val below: Boolean, val arrowFromX: Int, val arrowFromY: Int, val arrowToX: Int, val arrowToY: Int)

object GuideLayout {
    const val GAP = 28

    /** The bubble ([bw] × [bh]) below the control when there is room on a [sw] × [sh] screen, else above; kept on screen. */
    fun place(mark: GuideMark, bw: Int, bh: Int, sw: Int, sh: Int): GuidePlacement {
        val below = mark.y + mark.h + GAP + bh + 8 <= sh || mark.y - GAP - bh < 8
        val by = if (below) mark.y + mark.h + GAP else mark.y - GAP - bh
        val bx = (mark.centerX - bw / 2).coerceIn(8, (sw - bw - 8).coerceAtLeast(8))
        val fromX = mark.centerX.coerceIn(bx + 16, (bx + bw - 16).coerceAtLeast(bx + 16))
        val fromY = if (below) by else by + bh
        val toY = if (below) mark.y + mark.h + 4 else mark.y - 4
        return GuidePlacement(bx, by.coerceIn(0, (sh - bh).coerceAtLeast(0)), below, fromX, fromY, mark.centerX, toY)
    }
}
