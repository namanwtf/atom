package atom.voice.engine

import atom.core.ondevice.WakeModels
import atom.voice.audio.SpeechGate
import atom.voice.engine.WakePipeline.Companion.FRAME_SAMPLES
import java.util.Random
import kotlin.math.sqrt

/**
 * Turns the user's recorded "Hey ATOM"s into taught windows for [VoicePrint]. Each take gives three windows: as
 * recorded, and with noise added at 18 and 10 dB below the voice, so the taught voice is still recognised in a noisy
 * room. A take's window is the model's input at the frame where it scored highest. Not thread-safe.
 */
internal class VoiceTeach(models: WakeModels) {
    companion object {
        /** Synthetic background in front of a take, so the models have their 1.28 s of context before "hey". */
        const val LEAD_FRAMES = 20
        const val TAIL_FRAMES = 6
        /** Noise added to the extra copies, in dB below the voice. */
        val NOISE_SNR_DB = floatArrayOf(18f, 10f)
        /** A take whose closest match to the others is below this sounded unlike them (a cough, another phrase). */
        const val CONSISTENT = 0.6f
        /** At most this long of speech counts as one "Hey ATOM" (a whole sentence does not). */
        const val MAX_SPEECH_FRAMES = 32
    }

    /** One take: the windows it gave, the model's own best score on it, and whether it heard speech at all. */
    class Take(val windows: List<FloatArray>, val peak: Float)

    sealed interface Problem {
        data object NothingHeard : Problem
        data object TooLong : Problem
    }

    private val pipeline = WakePipeline(models)

    /** The take in [audio] (16 kHz mono), or what was wrong with it. */
    fun take(audio: ShortArray, seed: Long = 1): Result {
        val frames = audio.size / FRAME_SAMPLES
        val gate = SpeechGate()
        var first = -1
        var last = -1
        var speechEnergy = 0.0
        var speechSamples = 0
        var quietest = Double.MAX_VALUE
        for (f in 0 until frames) {
            val open = gate.process(audio, f * FRAME_SAMPLES, FRAME_SAMPLES)
            val rms = gate.lastRms.toDouble()
            if (rms < quietest) quietest = rms
            if (open && rms > gate.noiseFloor * 2) {
                if (first < 0) first = f
                last = f
                speechEnergy += rms * rms * FRAME_SAMPLES
                speechSamples += FRAME_SAMPLES
            }
        }
        if (first < 0 || speechSamples == 0) return Result.Bad(Problem.NothingHeard)
        if (last - first + 1 > MAX_SPEECH_FRAMES) return Result.Bad(Problem.TooLong)
        val speechRms = sqrt(speechEnergy / speechSamples)
        val floor = maxOf(quietest, 30.0)
        val rng = Random(seed)
        val windows = ArrayList<FloatArray>(1 + NOISE_SNR_DB.size)
        var peak = -1f
        val clean = withLead(audio, floor, rng)
        best(clean)?.let { (w, s) -> windows += w; peak = s }
        for (snr in NOISE_SNR_DB) {
            val noisy = clean.copyOf()
            val rms = speechRms / Math.pow(10.0, snr / 20.0)
            addNoise(noisy, rms, rng)
            best(noisy)?.let { (w, _) -> windows += w }
        }
        if (windows.isEmpty()) return Result.Bad(Problem.NothingHeard)
        return Result.Good(Take(windows, peak))
    }

    sealed interface Result {
        class Good(val take: Take) : Result
        class Bad(val problem: Problem) : Result
    }

    /**
     * The takes that agree with each other: each take's first window is compared with the other takes' windows, and
     * a take below [CONSISTENT] is left out (returned in the second list).
     */
    fun consistent(takes: List<Take>, center: FloatArray): Pair<List<Take>, List<Take>> {
        if (takes.size < 3) return takes to emptyList()
        val good = ArrayList<Take>()
        val odd = ArrayList<Take>()
        for ((i, t) in takes.withIndex()) {
            val others = takes.filterIndexed { j, _ -> j != i }.flatMap { it.windows }
            val m = VoicePrint(center, others).match(t.windows.first())
            if (m >= CONSISTENT) good += t else odd += t
        }
        return good to odd
    }

    private fun withLead(audio: ShortArray, floor: Double, rng: Random): ShortArray {
        val out = ShortArray((LEAD_FRAMES + TAIL_FRAMES) * FRAME_SAMPLES + audio.size)
        System.arraycopy(audio, 0, out, LEAD_FRAMES * FRAME_SAMPLES, audio.size)
        addNoise(out, floor, rng)
        return out
    }

    /** Adds smoothed Gaussian noise of about [rms] (a moving average over 4 samples, so not pure hiss). */
    private fun addNoise(buf: ShortArray, rms: Double, rng: Random) {
        val raw = DoubleArray(buf.size) { rng.nextGaussian() }
        var acc = 0.0
        var energy = 0.0
        val smooth = DoubleArray(buf.size)
        for (i in raw.indices) {
            acc += raw[i]
            if (i >= 4) acc -= raw[i - 4]
            smooth[i] = acc / 4
            energy += smooth[i] * smooth[i]
        }
        val scale = if (energy > 0) rms / sqrt(energy / buf.size) else 0.0
        for (i in buf.indices) {
            buf[i] = (buf[i] + smooth[i] * scale).toInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
        }
    }

    /** The window where the model scored highest on [audio], and that score. */
    private fun best(audio: ShortArray): Pair<FloatArray, Float>? {
        pipeline.reset()
        var bestScore = -1f
        var bestWindow: FloatArray? = null
        var off = 0
        while (off + FRAME_SAMPLES <= audio.size) {
            val s = pipeline.process(audio, off)
            if (s >= 0f && s > bestScore) {
                bestScore = s
                bestWindow = pipeline.window().copyOf()
            }
            off += FRAME_SAMPLES
        }
        return bestWindow?.let { it to bestScore }
    }
}
