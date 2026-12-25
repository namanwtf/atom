package atom.voice.engine

import atom.voice.audio.ShortRingBuffer
import atom.voice.audio.SpeechGate
import atom.voice.audio.TriggerDebouncer
import atom.voice.engine.WakePipeline.Companion.FRAME_SAMPLES

/**
 * The wake decision for one 80 ms frame, shared by the live listener and the debug replay of a recording: the cheap
 * speech gate, the pre-roll replayed into the models when it opens, the user's own voice when taught ([print]), and
 * the debouncer. Not thread-safe; one per listening session.
 */
internal class WakeDetector(
    private val pipeline: WakePipeline,
    private val debouncer: TriggerDebouncer,
    private val print: VoicePrint?,
    /** The detection bar in force, read each time the gate opens (the "More sensitive" switch can change). */
    private val threshold: () -> Float,
) {
    companion object {
        /** 19 x 80 ms = 1.52 s of pre-roll so the start of "hey" is not lost when the gate opens. */
        const val PREROLL_FRAMES = 19
    }

    private val ring = ShortRingBuffer(PREROLL_FRAMES * FRAME_SAMPLES)
    private val replay = ShortArray(ring.capacity)
    private val gate = SpeechGate()
    private var wasOpen = false

    /** Whether the stricter rule applied at the last open frame (another app played out loud). */
    var strict = false
        private set

    /** The highest score and the closest match to the taught voice seen so far (for the debug replay). */
    var bestScore = -1f
        private set
    var bestMatch = -1f
        private set

    /** Feeds one frame; [loud] is asked only while the gate is open. Returns true when "Hey ATOM" fires. */
    fun process(frame: ShortArray, nowMs: Long, loud: () -> Boolean): Boolean {
        ring.write(frame)
        val open = gate.process(frame)
        var triggered = false
        if (open) strict = loud()
        if (open && !wasOpen) {
            // Gate just opened: rebuild model context from the pre-roll (includes this frame), and pick up a changed
            // "More sensitive" setting.
            debouncer.threshold = threshold()
            pipeline.reset()
            debouncer.reset()
            val count = ring.copyTo(replay)
            var off = 0
            while (off + FRAME_SAMPLES <= count && !triggered) {
                triggered = judge(pipeline.process(replay, off), nowMs)
                off += FRAME_SAMPLES
            }
        } else if (open) {
            triggered = judge(pipeline.process(frame), nowMs)
        } else if (wasOpen) {
            debouncer.reset()
        }
        wasOpen = open
        return triggered
    }

    private fun judge(score: Float, nowMs: Long): Boolean {
        var matched = false
        if (print != null && score >= 0f) {
            val m = print.match(pipeline.window())
            if (m > bestMatch) bestMatch = m
            matched = score >= VoicePrint.LOW && m >= VoicePrint.MATCH
        }
        if (score > bestScore) bestScore = score
        // Taught and another app plays out loud: only the user's own voice wakes it (measured: other voices woke it
        // on 0-3 of 108 clips per test voice this way, against 6-9 of 108 with the 0.7 bar).
        return debouncer.onScore(score, nowMs, strict, matched, voiceOnly = print != null && strict)
    }
}
