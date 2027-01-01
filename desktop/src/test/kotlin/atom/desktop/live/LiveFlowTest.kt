package atom.desktop.live

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class LiveFlowTest {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    @AfterTest
    fun close() = scope.cancel()

    @Test
    fun aNewRequestCancelsTheOldOneAtOnceAndNeverRunsTwoTogether() = runBlocking {
        val runner = TurnRunner(scope)
        val running = AtomicInteger()
        var most = 0
        val firstStopped = CompletableDeferred<Long>()
        val secondStarted = CompletableDeferred<Long>()
        runner.start {
            running.incrementAndGet().also { most = maxOf(most, it) }
            try {
                delay(30_000) // a slow model answer
            } finally {
                running.decrementAndGet()
                firstStopped.complete(System.nanoTime())
            }
        }
        delay(100)
        assertTrue(runner.busy)
        val asked = System.nanoTime()
        val n = runner.start {
            most = maxOf(most, running.incrementAndGet())
            secondStarted.complete(System.nanoTime())
            running.decrementAndGet()
        }
        val started = withTimeout(2_000) { secondStarted.await() }
        val stopped = firstStopped.await()
        val ms = (started - asked) / 1_000_000
        println("LIVE_TIMING interrupt_to_new_turn_ms=$ms")
        assertTrue(ms < 250, "the new request started $ms ms after it was asked")
        assertTrue(stopped <= started, "the old request stopped before the new one started")
        assertEquals(1, most, "two requests ran at once")
        assertTrue(runner.current(n))
    }

    @Test
    fun stopEndsTheStepAndOldWorkIsNoLongerCurrent() = runBlocking {
        val runner = TurnRunner(scope)
        val stopped = CompletableDeferred<Unit>()
        val n = runner.start {
            try {
                delay(30_000)
            } finally {
                stopped.complete(Unit)
            }
        }
        delay(50)
        assertTrue(runner.cancel())
        withTimeout(1_000) { stopped.await() }
        assertFalse(runner.current(n))
        assertFalse(runner.busy)
        assertFalse(runner.cancel(), "nothing left to stop")
    }

    @Test
    fun guideStepsCountUpAndTellTheModelWhatTheUserDid() {
        val steps = GuideSteps()
        val a = steps.mark(100, 100, 80, 30, "Click Settings")
        val b = steps.mark(10, 10, 6, 6, "  ")
        assertEquals(1, a.step)
        assertEquals(2, b.step)
        assertEquals("Click here", b.caption)
        assertEquals(GuideSteps.MIN_SIDE, b.w, "tiny controls get a ring big enough to see")
        assertTrue(steps.outcome(a, GuideEvent.Click(140, 115)).contains("clicked it"))
        assertTrue(steps.outcome(a, GuideEvent.Click(190, 135)).contains("clicked it"), "a click just outside still counts")
        val elsewhere = steps.outcome(a, GuideEvent.Click(600, 400)) { x, y -> x / 2 to y / 2 }
        assertTrue(elsewhere.contains("somewhere else") && elsewhere.contains("300, 200"), elsewhere)
        assertTrue(steps.outcome(a, GuideEvent.Done).contains("says they did it"))
        assertTrue(steps.outcome(a, GuideEvent.ScreenChanged).contains("screen changed"))
        assertTrue(steps.outcome(a, GuideEvent.Quiet(60)).contains("60 seconds"))
        assertFalse(steps.ends(GuideEvent.Quiet(5)))
        assertTrue(steps.ends(GuideEvent.Click(0, 0)))
    }

    @Test
    fun theCaptionBubbleSitsBelowTheControlOrAboveWhenThereIsNoRoom() {
        val sw = 1440
        val sh = 900
        val top = GuideLayout.place(GuideMark(200, 40, 100, 30, "Click File", 1), 340, 74, sw, sh)
        assertTrue(top.below)
        assertTrue(top.bubbleY >= 40 + 30)
        val bottom = GuideLayout.place(GuideMark(700, 850, 100, 30, "Click the Dock", 1), 340, 74, sw, sh)
        assertFalse(bottom.below)
        assertTrue(bottom.bubbleY + 74 <= 850)
        val corner = GuideLayout.place(GuideMark(1420, 300, 20, 20, "Click it", 1), 340, 74, sw, sh)
        assertTrue(corner.bubbleX + 340 <= sw - 8, "kept on screen")
        // The painted parts of a highlight leave the control itself free to click.
        val mark = GuideMark(400, 300, 120, 40, "Click Share", 1)
        val rects = guideRects(mark, sw, sh)
        assertFalse(rects.any { r -> 460 >= r[0] && 460 < r[0] + r[2] && 320 >= r[1] && 320 < r[1] + r[3] })
    }
}
