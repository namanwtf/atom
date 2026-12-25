package atom.voice

import atom.core.ondevice.WakeModels
import atom.voice.audio.TriggerDebouncer
import atom.voice.engine.VoicePrint
import atom.voice.engine.VoiceTeach
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

class YourVoiceTest {
    private val n = VoicePrint.WINDOW_VALUES
    private val center = FloatArray(n) { 2f + (it % 7) * 0.1f }

    private fun window(seed: Int, scale: Float = 1f): FloatArray {
        val r = Random(seed)
        return FloatArray(n) { center[it] + scale * (r.nextFloat() - 0.5f) }
    }

    @Test
    fun theSameVoiceMatchesAndAnotherDoesNot() {
        val taught = window(1)
        val print = VoicePrint(center, listOf(taught, window(2)))
        assertTrue(abs(print.match(taught) - 1f) < 1e-4f, "a taught window matches itself")
        // Louder or quieter (the same direction away from the average speaker) still matches.
        val louder = FloatArray(n) { center[it] + 3f * (taught[it] - center[it]) }
        assertTrue(print.match(louder) > 0.999f)
        // An unrelated window is near 0, far below the bar.
        assertTrue(print.match(window(99)) < 0.3f, "unrelated: ${print.match(window(99))}")
        assertEquals(2, print.size)
    }

    @Test
    fun onlyTheLastFramesAreCompared() {
        val taught = window(1)
        val print = VoicePrint(center, listOf(taught))
        // The first 10 embeddings ("hey" and before) differ completely; the last 6 ("ATOM") are the same.
        val other = window(7)
        val start = (VoicePrint.WINDOW - VoicePrint.FRAMES) * VoicePrint.DIM
        System.arraycopy(taught, start, other, start, n - start)
        assertTrue(print.match(other) > 0.999f)
    }

    @Test
    fun aMatchNeedsAtLeastTheLowScore() {
        val taught = window(1)
        val print = VoicePrint(center, listOf(taught))
        assertTrue(print.matches(taught, VoicePrint.LOW))
        assertFalse(print.matches(taught, VoicePrint.LOW / 2))
        assertFalse(print.matches(window(99), 0.9f))
        assertFalse(VoicePrint(center, emptyList()).matches(taught, 1f))
    }

    @Test
    fun aMatchedFrameWakesBelowTheBarAndOnlyItWhileAVideoPlays() {
        val d = TriggerDebouncer(threshold = 0.5f, consecutive = 1)
        assertFalse(d.onScore(0.2f, 0))
        assertTrue(d.onScore(0.2f, 80, matched = true))
        // Taught, another app playing out loud: a high score without the user's voice does not wake it.
        val v = TriggerDebouncer(threshold = 0.5f, consecutive = 1)
        assertFalse(v.onScore(0.95f, 0, strict = true, voiceOnly = true))
        assertTrue(v.onScore(0.3f, 80, strict = true, matched = true, voiceOnly = true))
        // "Not ready" never counts, matched or not.
        val r = TriggerDebouncer(threshold = 0.5f, consecutive = 1)
        assertFalse(r.onScore(-1f, 0, matched = true))
    }

    /** Models that score every window 0.3 and give each embedding the frame's loudness, so takes are comparable. */
    private class FakeModels : WakeModels {
        override val classifierFrames = 16
        private var loud = 0f
        override fun melspectrogram(audio: FloatArray, out: FloatArray) {
            loud = audio.takeLast(1280).map { abs(it) }.average().toFloat() / 1000f
            out.fill(loud)
        }
        override fun embedding(melWindow: FloatArray, out: FloatArray) {
            for (i in out.indices) out[i] = melWindow.last() * (1 + i % 5)
        }
        override fun classify(embeddings: FloatArray): Float = 0.3f
        override fun close() {}
    }

    private fun audio(quietMs: Int, toneMs: Int, after: Int = 300): ShortArray {
        val r = Random(3)
        val total = (quietMs + toneMs + after) * 16
        return ShortArray(total) { i ->
            val noise = (r.nextFloat() - 0.5f) * 100f
            val tone = if (i in quietMs * 16 until (quietMs + toneMs) * 16) 6000 * sin(2 * PI * 220 * i / 16000).toFloat() else 0f
            (noise + tone).toInt().toShort()
        }
    }

    @Test
    fun aTakeGivesThreeWindowsAndSaysWhatWasWrong() {
        val teach = VoiceTeach(FakeModels())
        val good = teach.take(audio(500, 700))
        assertIs<VoiceTeach.Result.Good>(good)
        assertEquals(3, good.take.windows.size, "as recorded, and with noise at 18 and 10 dB")
        assertEquals(0.3f, good.take.peak)
        assertIs<VoiceTeach.Result.Bad>(teach.take(audio(2000, 0))).also { assertEquals(VoiceTeach.Problem.NothingHeard, it.problem) }
        assertIs<VoiceTeach.Result.Bad>(teach.take(audio(500, 3500))).also { assertEquals(VoiceTeach.Problem.TooLong, it.problem) }
    }
}
