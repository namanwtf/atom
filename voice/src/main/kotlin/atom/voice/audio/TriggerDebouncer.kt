package atom.voice.audio

/**
 * Turns per-frame classifier scores into discrete triggers: [consecutive] frames at or above [threshold] fire
 * once, then everything is ignored for [cooldownMs].
 *
 * Strict (another app plays sound out of the phone's own speaker, which the microphone hears as well as the user):
 * the bar is at least [strictThreshold] and [strictConsecutive] frames in a row must clear it. Videos, music and
 * games woke "Hey ATOM" with single frames that only just cleared the normal bar.
 */
class TriggerDebouncer(
    @Volatile var threshold: Float = 0.5f,
    private val consecutive: Int = 2,
    private val cooldownMs: Long = 2_000,
    private val strictThreshold: Float = STRICT_THRESHOLD,
    private val strictConsecutive: Int = STRICT_CONSECUTIVE,
) {
    companion object {
        const val STRICT_THRESHOLD = 0.8f
        const val STRICT_CONSECUTIVE = 2
    }

    private var streak = 0
    private var cooldownUntil = Long.MIN_VALUE

    fun reset() {
        streak = 0
    }

    /**
     * Returns true exactly when a trigger fires. A negative score means "not ready" and breaks the streak. [strict]:
     * the stricter rule for while another app plays sound (see the class).
     */
    fun onScore(score: Float, nowMs: Long, strict: Boolean = false): Boolean {
        if (nowMs < cooldownUntil) {
            streak = 0
            return false
        }
        val bar = if (strict) maxOf(threshold, strictThreshold) else threshold
        val need = if (strict) maxOf(consecutive, strictConsecutive) else consecutive
        if (score < 0f || score < bar) {
            streak = 0
            return false
        }
        streak++
        if (streak >= need) {
            streak = 0
            cooldownUntil = nowMs + cooldownMs
            return true
        }
        return false
    }
}
