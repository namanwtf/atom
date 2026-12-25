package atom.voice.engine

import atom.core.ondevice.WakeShapes
import kotlin.math.sqrt

/**
 * The user's own "Hey ATOM", taught in Settings: a few of the model's 16-embedding windows taken where the user said
 * it, each compared with what the microphone hears now.
 *
 * Only the last [FRAMES] embeddings (about half a second: the "ATOM" part) are compared, after taking away the
 * window an average speaker gives ([center]), so what is left is how this voice says the word. The shipped model was
 * trained on synthetic voices only and misses many real ones: with the user's own windows, a frame whose score is
 * at least [LOW] wakes when it matches one of them by [MATCH] or more.
 *
 * Measured with the shipped models on synthetic voices (espeak-ng, offline, the phone code copied: 4 voices, 40
 * "Hey ATOM"s each with noise at 8-30 dB, 54 other phrases each said in the same voice, 108 by other voices):
 * taught from 4 takes (each also with noise added at 18 and 10 dB), recall went from 0.15 / 0.47 / 0.93 / 0.93 to
 * 0.80 / 1.00 / 1.00 / 1.00. False wakes on the user's own look-alike phrases ("hey adam", "hey anna") went from
 * 0 / 0 / 5 / 4 to 1 / 4 / 5 / 4 of 54; on other voices while a video plays (only a match counts then) 1 / 1 / 3 / 0
 * of 108.
 */
internal class VoicePrint(center: FloatArray, windows: List<FloatArray>) {
    companion object {
        const val FRAMES = 6
        const val MATCH = 0.78f
        const val LOW = 0.02f
        const val DIM = WakeShapes.EMBEDDING_DIM
        const val WINDOW = 16
        const val WINDOW_VALUES = WINDOW * DIM
        private const val START = (WINDOW - FRAMES) * DIM
        private const val TAIL = FRAMES * DIM
    }

    private val center = center.copyOfRange(START, START + TAIL).also { require(center.size == WINDOW_VALUES) }
    private val templates: List<FloatArray> = windows.map { require(it.size == WINDOW_VALUES); tail(it) }
    private val scratch = FloatArray(TAIL)

    val size: Int get() = templates.size

    /** How closely [window] (16 x 96, oldest first) matches the closest taught window, -1..1. Not thread-safe. */
    fun match(window: FloatArray, offset: Int = 0): Float {
        if (templates.isEmpty()) return -1f
        var norm = 0f
        for (i in 0 until TAIL) {
            val v = window[offset + START + i] - center[i]
            scratch[i] = v
            norm += v * v
        }
        if (norm <= 0f) return -1f
        val inv = 1f / sqrt(norm)
        var best = -1f
        for (t in templates) {
            var dot = 0f
            for (i in 0 until TAIL) dot += scratch[i] * t[i]
            val c = dot * inv
            if (c > best) best = c
        }
        return best
    }

    /** True when a frame scored [score] with [window] counts as the user's own "Hey ATOM". */
    fun matches(window: FloatArray, score: Float): Boolean = score >= LOW && match(window) >= MATCH

    private fun tail(w: FloatArray): FloatArray {
        val out = FloatArray(TAIL)
        var norm = 0f
        for (i in 0 until TAIL) {
            val v = w[START + i] - center[i]
            out[i] = v
            norm += v * v
        }
        val inv = if (norm > 0f) 1f / sqrt(norm) else 0f
        for (i in 0 until TAIL) out[i] *= inv
        return out
    }
}
