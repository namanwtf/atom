package atom.voice

import atom.voice.audio.TriggerDebouncer
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class TriggerDebouncerTest {
    @Test
    fun singleFrameAboveThresholdDoesNotTrigger() {
        val d = TriggerDebouncer(threshold = 0.5f)
        assertFalse(d.onScore(0.9f, 0))
        assertFalse(d.onScore(0.1f, 80))
        assertFalse(d.onScore(0.9f, 160))
        assertFalse(d.onScore(0.4f, 240))
    }

    @Test
    fun twoConsecutiveFramesTriggerOnce() {
        val d = TriggerDebouncer(threshold = 0.5f)
        assertFalse(d.onScore(0.6f, 0))
        assertTrue(d.onScore(0.5f, 80))
        assertFalse(d.onScore(0.9f, 160))
    }

    @Test
    fun notReadyScoreBreaksStreak() {
        val d = TriggerDebouncer(threshold = 0.5f)
        assertFalse(d.onScore(0.9f, 0))
        assertFalse(d.onScore(-1f, 80))
        assertFalse(d.onScore(0.9f, 160))
        assertTrue(d.onScore(0.9f, 240))
    }

    @Test
    fun cooldownSuppressesForTwoSeconds() {
        val d = TriggerDebouncer(threshold = 0.5f)
        d.onScore(0.9f, 0)
        assertTrue(d.onScore(0.9f, 80))
        var t = 160L
        while (t < 2080) {
            assertFalse(d.onScore(0.99f, t), "triggered during cooldown at $t")
            t += 80
        }
        // After the cooldown a fresh pair of frames is needed.
        assertFalse(d.onScore(0.9f, 2080))
        assertTrue(d.onScore(0.9f, 2160))
    }

    @Test
    fun thresholdIsConfigurableAndResetClearsStreak() {
        val d = TriggerDebouncer(threshold = 0.8f)
        assertFalse(d.onScore(0.7f, 0))
        assertFalse(d.onScore(0.7f, 80))
        assertFalse(d.onScore(0.85f, 160))
        d.reset()
        assertFalse(d.onScore(0.85f, 240))
        assertTrue(d.onScore(0.85f, 320))
        d.threshold = 0.3f
        assertFalse(d.onScore(0.35f, 5000))
        assertTrue(d.onScore(0.35f, 5080))
    }

    @Test
    fun theServiceRuleFiresOnOneFrameAsTheModelWasTested() {
        val d = TriggerDebouncer(threshold = 0.5f, consecutive = 1)
        assertFalse(d.onScore(0.49f, 0))
        assertTrue(d.onScore(0.5f, 80))
        // Then the cooldown holds it off.
        assertFalse(d.onScore(0.9f, 160))
        assertTrue(d.onScore(0.9f, 2_080))
    }

    @Test
    fun whileAnotherAppPlaysTheBarIsHigher() {
        val d = TriggerDebouncer(threshold = 0.5f, consecutive = 1)
        // A video's frame that only just clears the normal bar no longer wakes it.
        assertFalse(d.onScore(0.6f, 0, strict = true))
        assertFalse(d.onScore(0.69f, 80, strict = true))
        assertTrue(d.onScore(0.72f, 160, strict = true))
        // "More sensitive" does not lower the strict bar.
        val s = TriggerDebouncer(threshold = 0.21f, consecutive = 1)
        assertFalse(s.onScore(0.5f, 0, strict = true))
        assertTrue(s.onScore(0.5f, 80))
        // Two frames in a row asked for by the caller still apply.
        val two = TriggerDebouncer(threshold = 0.5f, consecutive = 2)
        assertFalse(two.onScore(0.9f, 0, strict = true))
        assertTrue(two.onScore(0.9f, 80, strict = true))
    }
}
