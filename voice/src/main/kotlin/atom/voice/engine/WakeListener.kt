package atom.voice.engine

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.os.Debug
import android.os.Handler
import android.os.Process
import android.os.SystemClock
import atom.core.ondevice.WakeModelsLoad
import atom.voice.audio.PlaybackWatch
import atom.voice.audio.ShortRingBuffer
import atom.voice.audio.SpeechGate
import atom.voice.audio.TriggerDebouncer
import atom.voice.engine.WakePipeline.Companion.FRAME_SAMPLES

/**
 * One listening session: takes the models from [models] (loaded once per service lifetime), opens the microphone,
 * runs the gate + pipeline on one dedicated background-priority thread (scheduled on the little cores), and
 * releases the microphone and hands the models back when it ends.
 * A session ends on [stop], on a trigger, or on an error; callbacks are posted to [callbackHandler].
 *
 * Per 80 ms frame with the gate closed the cost is one blocking read, a 2.5 KB ring-buffer copy and the VAD pass;
 * the three models run only while the gate is open.
 */
internal class WakeListener(
    private val context: Context,
    /** Owned by the caller so the 2 s cooldown survives listener restarts. */
    private val debouncer: TriggerDebouncer,
    /** Owned by the caller so the models are loaded once, not on every session. */
    private val models: WakeModelCache,
    private val callbackHandler: Handler,
    private val listener: Callback,
) {
    interface Callback {
        fun onWakeWord()
        /** The microphone could not be opened or was lost (busy / dead); retried on the next device event. */
        fun onMicUnavailable(reason: String)
        /** Cannot run at all (bad model, no permission). */
        fun onFatal(reason: String)
    }

    companion object {
        const val SAMPLE_RATE = 16_000
        /** 19 x 80 ms = 1.52 s of pre-roll so the start of "hey" is not lost when the gate opens. */
        const val PREROLL_FRAMES = 19
        /** How often the measured cost is added to today's total while listening. */
        const val TALLY_MS = 60_000L
    }

    private val lock = Any()
    private var record: AudioRecord? = null

    /**
     * The phone's echo canceller on our capture, where it has one: on while another app plays sound out loud, so
     * what the phone plays is taken out of what the models hear. Off otherwise (it would only cost).
     */
    private var echo: AcousticEchoCanceler? = null
    private val playback = PlaybackWatch(context)
    private var thread: Thread? = null

    @Volatile
    private var running = false

    /** Session id of our AudioRecord (0 when not recording), used to tell our capture apart from other apps'. */
    @Volatile
    var audioSessionId: Int = 0
        private set

    fun start() {
        if (thread != null) return
        running = true
        thread = Thread(::loop, "atom-wakeword").apply { start() }
    }

    /** Stops and waits for the mic to be released and the models handed back. Safe to call more than once. */
    fun stop() {
        running = false
        synchronized(lock) { runCatching { record?.stop() } } // unblocks a pending read
        thread?.let { if (it !== Thread.currentThread()) it.join(1_000) }
        thread = null
    }

    private fun loop() {
        Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND)
        var outcome: () -> Unit = {}
        var acquired = false
        var failed = false
        try {
            when (val result = models.acquire()) {
                is WakeModelsLoad.Failed -> {
                    // Not running: the session was stopped (or the service closed the cache) while it waited.
                    outcome = if (running) ({ listener.onFatal(result.reason) }) else ({})
                    return
                }
                is WakeModelsLoad.Ok -> {
                    acquired = true
                    if (!running) return
                    val rec = openMic() ?: run {
                        outcome = { listener.onMicUnavailable("Microphone unavailable") }
                        return
                    }
                    outcome = runLoop(rec, WakePipeline(result.models))
                }
            }
        } catch (e: SecurityException) {
            outcome = { listener.onFatal("Microphone permission not granted") }
        } catch (e: Exception) {
            failed = true
            val reason = "Microphone error: ${e.message ?: e.javaClass.simpleName}"
            outcome = if (running) ({ listener.onMicUnavailable(reason) }) else ({})
        } finally {
            synchronized(lock) {
                record?.let { runCatching { it.stop() }; it.release() }
                record = null
            }
            echo?.let { runCatching { it.release() } }
            echo = null
            audioSessionId = 0
            if (acquired) models.release(discard = failed)
            val result = outcome
            callbackHandler.post(result)
        }
    }

    private fun openMic(): AudioRecord? {
        if (context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            throw SecurityException("RECORD_AUDIO not granted")
        }
        val minBuf = AudioRecord.getMinBufferSize(SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        if (minBuf <= 0) return null
        val rec = AudioRecord.Builder()
            .setAudioSource(MediaRecorder.AudioSource.VOICE_RECOGNITION)
            .setAudioFormat(
                AudioFormat.Builder()
                    .setSampleRate(SAMPLE_RATE)
                    .setChannelMask(AudioFormat.CHANNEL_IN_MONO)
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .build(),
            )
            .setBufferSizeInBytes(maxOf(minBuf, FRAME_SAMPLES * 2 * 4))
            .build()
        synchronized(lock) {
            if (!running || rec.state != AudioRecord.STATE_INITIALIZED) {
                rec.release()
                return null
            }
            record = rec
            audioSessionId = rec.audioSessionId // set before recording starts, so our own config is recognised
            rec.startRecording()
        }
        echo = if (AcousticEchoCanceler.isAvailable()) {
            runCatching { AcousticEchoCanceler.create(rec.audioSessionId)?.apply { enabled = false } }.getOrNull()
        } else {
            null
        }
        return if (rec.recordingState == AudioRecord.RECORDSTATE_RECORDING) rec else null
    }

    private fun runLoop(rec: AudioRecord, pipeline: WakePipeline): () -> Unit {
        val frame = ShortArray(FRAME_SAMPLES)
        val ring = ShortRingBuffer(PREROLL_FRAMES * FRAME_SAMPLES)
        val replay = ShortArray(ring.capacity)
        val gate = SpeechGate()
        // Measured cost, added to today's total about once a minute and when the session ends.
        var since = SystemClock.elapsedRealtime()
        var cpuSince = Debug.threadCpuTimeNanos()
        fun tally() {
            val now = SystemClock.elapsedRealtime()
            val cpu = Debug.threadCpuTimeNanos()
            atom.voice.WakeUsage.add(context, now - since, if (cpu >= 0 && cpuSince >= 0) (cpu - cpuSince) / 1_000_000 else 0)
            since = now
            cpuSince = cpu
        }
        try {
            return listen(rec, pipeline, frame, ring, replay, gate) { if (SystemClock.elapsedRealtime() - since >= TALLY_MS) tally() }
        } finally {
            runCatching { tally() }
        }
    }

    private fun listen(
        rec: AudioRecord,
        pipeline: WakePipeline,
        frame: ShortArray,
        ring: ShortRingBuffer,
        replay: ShortArray,
        gate: SpeechGate,
        onFrame: () -> Unit,
    ): () -> Unit {
        var wasOpen = false
        var strict = false
        while (running) {
            var filled = 0
            while (filled < FRAME_SAMPLES && running) {
                val n = rec.read(frame, filled, FRAME_SAMPLES - filled, AudioRecord.READ_BLOCKING)
                if (n < 0) {
                    return if (running) ({ listener.onMicUnavailable("Microphone lost ($n)") }) else ({})
                }
                filled += n
            }
            if (!running) break
            onFrame()
            ring.write(frame)
            val open = gate.process(frame)
            var triggered = false
            if (open) {
                // Another app playing out loud: the echo canceller on, and a stricter bar (see TriggerDebouncer).
                strict = playback.loud(SystemClock.elapsedRealtime())
                echo?.let { e -> runCatching { if (e.enabled != strict) e.enabled = strict } }
            }
            if (open && !wasOpen) {
                // Gate just opened: rebuild model context from the pre-roll (includes this frame), and pick up a
                // changed "More sensitive" setting.
                debouncer.threshold = atom.voice.Wake.threshold()
                pipeline.reset()
                debouncer.reset()
                val count = ring.copyTo(replay)
                var off = 0
                while (off + FRAME_SAMPLES <= count && !triggered) {
                    triggered = debouncer.onScore(pipeline.process(replay, off), SystemClock.elapsedRealtime(), strict)
                    off += FRAME_SAMPLES
                }
            } else if (open) {
                triggered = debouncer.onScore(pipeline.process(frame), SystemClock.elapsedRealtime(), strict)
            } else if (wasOpen) {
                debouncer.reset()
            }
            wasOpen = open
            if (triggered) {
                running = false
                return { listener.onWakeWord() }
            }
        }
        return {}
    }
}
