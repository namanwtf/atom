package atom.voice

import android.content.Context
import atom.core.ondevice.WakeModelsLoad
import atom.voice.audio.TriggerDebouncer
import atom.voice.engine.VoiceTeach
import atom.voice.engine.WakeDetector
import atom.voice.engine.WakePipeline
import atom.voice.engine.WakePipeline.Companion.FRAME_SAMPLES

/**
 * Drives "Teach ATOM your voice" and the wake decision from recordings instead of the microphone, with the same code
 * the dialog and the listener run: for the end-to-end checks (debug builds call it), where the emulator has no
 * voice to hear. Blocking; off the main thread.
 */
object YourVoiceCheck {
    /** Teaches from [takes] (16 kHz mono) as the dialog would; returns a one-line summary or "error: ...". */
    fun teach(context: Context, takes: List<ShortArray>): String {
        val models = when (val load = Wake.loadModels()) {
            is WakeModelsLoad.Failed -> return "error: ${load.reason}"
            is WakeModelsLoad.Ok -> load.models
        }
        return try {
            val teach = VoiceTeach(models)
            val good = ArrayList<VoiceTeach.Take>()
            val problems = ArrayList<String>()
            for ((i, audio) in takes.withIndex()) {
                when (val r = teach.take(audio, seed = i + 1L)) {
                    is VoiceTeach.Result.Good -> good += r.take
                    is VoiceTeach.Result.Bad -> problems += "take ${i + 1}: ${r.problem}"
                }
            }
            val (kept, odd) = teach.consistent(good, YourVoice.center(context))
            if (kept.isEmpty()) return "error: no usable take (${problems.joinToString()})"
            YourVoice.save(context, kept.flatMap { it.windows }, kept.size)
            "ok: taught ${kept.size} takes (${kept.sumOf { it.windows.size }} windows); peaks " +
                kept.joinToString(",") { "%.2f".format(it.peak) } + "; left out ${odd.size}" +
                if (problems.isEmpty()) "" else "; ${problems.joinToString()}"
        } catch (e: Exception) {
            "error: ${e.message ?: e.javaClass.simpleName}"
        } finally {
            models.close()
        }
    }

    /**
     * Whether [audio] (16 kHz mono) would wake "Hey ATOM" now, through the listener's own gate, pre-roll, models,
     * taught voice and bar; [loud]: as if another app played out loud. 1.6 s of quiet is put in front, as the
     * microphone would have heard before.
     */
    fun wake(context: Context, audio: ShortArray, loud: Boolean): String {
        val models = when (val load = Wake.loadModels()) {
            is WakeModelsLoad.Failed -> return "error: ${load.reason}"
            is WakeModelsLoad.Ok -> load.models
        }
        return try {
            val print = YourVoice.print(context)
            val detector = WakeDetector(WakePipeline(models), TriggerDebouncer(consecutive = 1), print, Wake::threshold)
            val lead = VoiceTeach.LEAD_FRAMES * FRAME_SAMPLES
            val r = java.util.Random(5)
            val samples = ShortArray(lead + audio.size) { i -> if (i < lead) (r.nextGaussian() * 30).toInt().toShort() else audio[i - lead] }
            val frame = ShortArray(FRAME_SAMPLES)
            var woke = false
            var t = 0L
            var off = 0
            while (!woke && off + FRAME_SAMPLES <= samples.size) {
                System.arraycopy(samples, off, frame, 0, FRAME_SAMPLES)
                woke = detector.process(frame, t) { loud }
                off += FRAME_SAMPLES
                t += 80
            }
            "wake=$woke score=${"%.3f".format(detector.bestScore)} match=${"%.3f".format(detector.bestMatch)} taught=${print != null}"
        } catch (e: Exception) {
            "error: ${e.message ?: e.javaClass.simpleName}"
        } finally {
            models.close()
        }
    }

    /** 16 kHz mono 16-bit PCM from a WAV file's bytes (its "data" chunk). */
    fun pcm(wav: ByteArray): ShortArray {
        val b = java.nio.ByteBuffer.wrap(wav).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        var p = 12
        while (p + 8 <= wav.size) {
            val id = String(wav, p, 4, Charsets.US_ASCII)
            val len = b.getInt(p + 4)
            if (id == "data") {
                val n = minOf(len, wav.size - p - 8) / 2
                return ShortArray(n) { b.getShort(p + 8 + it * 2) }
            }
            p += 8 + len + (len and 1)
        }
        error("no data chunk")
    }
}
