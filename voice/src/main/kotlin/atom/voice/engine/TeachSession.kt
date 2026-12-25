package atom.voice.engine

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import atom.core.ondevice.WakeModels
import atom.core.ondevice.WakeModelsLoad
import atom.voice.Wake
import atom.voice.audio.SpeechGate
import atom.voice.engine.WakePipeline.Companion.FRAME_SAMPLES

/**
 * Teaching "Hey ATOM" the user's voice from the Settings dialog: holds the wake-word models, pauses the listener
 * (ATOM's own voice capture is on) and records one take at a time. Blocking calls; run them off the main thread.
 */
internal class TeachSession private constructor(private val context: Context, private val models: WakeModels) : AutoCloseable {
    companion object {
        const val MAX_FRAMES = 50 // 4 s
        /** The take ends this many quiet frames after the voice stops (about half a second). */
        const val END_QUIET_FRAMES = 6
        /** Quiet frames kept in front of the voice. */
        const val KEEP_BEFORE = 6

        /** Opens a session, or says why it cannot (no microphone permission, no on-device AI pack). */
        fun open(context: Context): Pair<TeachSession?, String?> {
            if (context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                return null to Wake.REASON_NO_PERMISSION
            }
            return when (val load = Wake.loadModels()) {
                is WakeModelsLoad.Failed -> null to load.reason
                is WakeModelsLoad.Ok -> {
                    Wake.ownVoiceStarted()
                    TeachSession(context.applicationContext, load.models) to null
                }
            }
        }
    }

    val teach = VoiceTeach(models)
    private var closed = false

    /**
     * Records one "Hey ATOM": up to 4 s, ending about half a second after the voice stops. [level] gets 0..1 per
     * 80 ms frame. Returns the 16 kHz samples, or null when the microphone could not be opened or [cancelled].
     */
    fun record(level: (Float) -> Unit, cancelled: () -> Boolean): ShortArray? {
        val minBuf = AudioRecord.getMinBufferSize(WakeListener.SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        if (minBuf <= 0) return null
        val rec = try {
            AudioRecord.Builder()
                .setAudioSource(MediaRecorder.AudioSource.VOICE_RECOGNITION) // the listener's own source
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setSampleRate(WakeListener.SAMPLE_RATE)
                        .setChannelMask(AudioFormat.CHANNEL_IN_MONO)
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .build(),
                )
                .setBufferSizeInBytes(maxOf(minBuf, FRAME_SAMPLES * 2 * 4))
                .build()
        } catch (e: SecurityException) {
            return null
        }
        try {
            if (rec.state != AudioRecord.STATE_INITIALIZED) return null
            rec.startRecording()
            val out = ShortArray(MAX_FRAMES * FRAME_SAMPLES)
            val gate = SpeechGate()
            var frames = 0
            var started = -1
            var quiet = 0
            while (frames < MAX_FRAMES && !cancelled()) {
                var filled = 0
                val off = frames * FRAME_SAMPLES
                while (filled < FRAME_SAMPLES) {
                    val n = rec.read(out, off + filled, FRAME_SAMPLES - filled, AudioRecord.READ_BLOCKING)
                    if (n < 0) return null
                    filled += n
                }
                val open = gate.process(out, off, FRAME_SAMPLES)
                level((gate.lastRms / 4_000f).coerceIn(0f, 1f))
                val voice = open && gate.lastRms > gate.noiseFloor * 2
                if (voice) {
                    if (started < 0) started = frames
                    quiet = 0
                } else if (started >= 0) {
                    quiet++
                }
                frames++
                if (started >= 0 && quiet >= END_QUIET_FRAMES) break
            }
            if (cancelled()) return null
            val from = if (started < 0) 0 else maxOf(0, started - KEEP_BEFORE) * FRAME_SAMPLES
            return out.copyOfRange(from, frames * FRAME_SAMPLES)
        } finally {
            runCatching { rec.stop() }
            rec.release()
        }
    }

    override fun close() {
        if (closed) return
        closed = true
        runCatching { models.close() }
        Wake.ownVoiceEnded()
    }
}
