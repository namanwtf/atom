package atom.overlay.hey

/**
 * The listening light's motion, as plain numbers so it is unit-tested: the colours turning round the screen edge,
 * and swells of the bloom with each syllable. Main thread only.
 */
internal object HeyMotion {
    /** One full turn of the colours round the edge while listening. */
    const val FLOW_MS = 4_800L

    /** How long a syllable's swell takes to rise and fade. */
    const val WAVE_MS = 900L

    /** How far round the edge the colours have turned (0..1) at [elapsedMs] since listening started. */
    fun flowTurn(elapsedMs: Long): Float = (elapsedMs % FLOW_MS).toFloat() / FLOW_MS

    /** How much a swell adds to the bloom (0..1) at [progress] through it: a quick rise, then a soft fade. */
    fun swell(strength: Float, progress: Float): Float {
        val p = progress.coerceIn(0f, 1f)
        val rise = (p / 0.15f).coerceAtMost(1f)
        val fade = 1f - ((p - 0.15f) / 0.85f).coerceIn(0f, 1f)
        return strength * rise * fade * fade
    }

    /** A wave's progress (0 at the edge .. 1 fully inward and faded), or null once it is over. */
    fun waveProgress(wave: Wave, nowMs: Long): Float? {
        val age = nowMs - wave.startMs
        if (age < 0) return 0f
        if (age >= WAVE_MS) return null
        return age.toFloat() / WAVE_MS
    }

    fun frac(x: Float): Float = x - kotlin.math.floor(x)
}

/** A swell of the bloom from one syllable: when it started and how strong it is (0..1). */
internal data class Wave(val startMs: Long, val strength: Float)

/**
 * Turns the voice into waves: a rise in loudness (a syllable) or new recognised words each send one, at most every
 * [MIN_GAP_MS] and never more than [MAX] at once. Silence sends nothing.
 */
internal class HeyWaves {
    private val live = ArrayList<Wave>(MAX)
    private var trough = 0f
    private var lastSpawn = Long.MIN_VALUE / 2

    val waves: List<Wave> get() = live

    /** The recognizer's loudness (0..1). A clear rise from the last quiet point sends a wave. */
    fun onLevel(level: Float, nowMs: Long) {
        if (level < trough) trough = level
        if (level >= LOUD && level - trough >= RISE) {
            spawn(nowMs, level)
            trough = level
        }
        // Falling back towards quiet re-arms the next syllable.
        if (level < trough + FALL) trough = minOf(trough, level)
    }

    /** New words from the recognizer: also a wave, for recognizers that report no loudness. */
    fun onWords(nowMs: Long) = spawn(nowMs, WORDS_STRENGTH)

    /** Drops finished waves; true while any remains. */
    fun prune(nowMs: Long): Boolean {
        live.removeAll { HeyMotion.waveProgress(it, nowMs) == null }
        return live.isNotEmpty()
    }

    fun clear() {
        live.clear()
        trough = 0f
    }

    private fun spawn(nowMs: Long, strength: Float) {
        if (nowMs - lastSpawn < MIN_GAP_MS) return
        lastSpawn = nowMs
        if (live.size >= MAX) live.removeAt(0)
        live += Wave(nowMs, strength.coerceIn(0.3f, 1f))
    }

    companion object {
        const val MIN_GAP_MS = 160L
        const val MAX = 6
        const val LOUD = 0.35f
        const val RISE = 0.12f
        const val FALL = 0.05f
        const val WORDS_STRENGTH = 0.6f
    }
}
