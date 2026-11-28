package atom.app.ui.chat

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * While a task runs the chat's "working" signs step a few times a second instead of animating every frame (#69):
 * a continuous animation kept the chat redrawing for the whole task and typed keys waited seconds.
 */
class RunMotionTest {
    @Test
    fun theWaveLightsOneDotAtATime() {
        for (tick in 0 until 6) {
            val alphas = (0 until 3).map { RunMotion.wave(it, tick) }
            assertEquals(listOf(0.22f, 0.5f, 1f), alphas.sorted(), "tick $tick: $alphas")
            assertEquals(tick % 3, alphas.indexOf(1f), "the lit dot travels")
        }
    }

    @Test
    fun breathingAlternates() {
        assertEquals(listOf(1f, 0.3f, 1f, 0.3f), (0 until 4).map { RunMotion.breath(it, 0.3f) })
    }

    @Test
    fun stepsAreSlowEnoughToLeaveTheMainThreadAlone() {
        assertTrue(RunMotion.STEP_MS >= 500)
        // Every period is a multiple of the shared step, so all signs change in the same frame.
        listOf(RunMotion.WAVE_MS, RunMotion.BREATH_MS, 1_000L).forEach { assertEquals(0L, it % RunMotion.STEP_MS, "$it") }
    }

    @Test
    fun stepsFallOnSharedClockBoundaries() {
        assertEquals(500L, RunMotion.nextStepIn(10_000, 500))
        assertEquals(1L, RunMotion.nextStepIn(10_499, 500))
        assertEquals(300L, RunMotion.nextStepIn(10_700, 1_000))
        assertEquals(20, RunMotion.stepOf(10_000, 500))
        assertEquals(RunMotion.stepOf(10_999, 1_000), RunMotion.stepOf(10_000, 1_000))
    }

    @Test
    fun theChatHasNoEndlessFrameByFrameAnimation() {
        val dir = File("src/main/kotlin/atom/app/ui/chat")
        assertTrue(dir.isDirectory, dir.absolutePath)
        val offenders = dir.walkTopDown().filter { it.extension == "kt" }.filter { f ->
            val text = f.readText()
            "rememberInfiniteTransition" in text || "infiniteRepeatable" in text
        }.map { it.name }.toList()
        assertTrue(offenders.isEmpty(), "use rememberTick for motion shown while a task runs: $offenders")
    }
}
