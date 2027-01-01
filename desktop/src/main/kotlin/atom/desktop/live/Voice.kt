package atom.desktop.live

import atom.desktop.DesktopAi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import java.io.ByteArrayOutputStream
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration
import java.util.Base64
import java.util.UUID
import javax.sound.sampled.AudioFormat
import javax.sound.sampled.AudioSystem
import javax.sound.sampled.SourceDataLine
import javax.sound.sampled.TargetDataLine
import kotlin.math.sqrt

/** A key the voice can use, from the AI the user chose or one of the others the phone shared. */
data class VoiceKey(val provider: String, val key: String, val model: String)

/**
 * How Live listens and talks, from the AI the user chose, never one fixed vendor: the chosen provider's real-time
 * voice when it has one (OpenAI Realtime, Gemini Live); else speech to text with a key the user already has
 * (OpenAI, Groq or Gemini, the chosen one first) and the computer's own voice for answers; else typing only.
 * Pure, so each case is unit-tested.
 */
object VoicePlan {
    class Plan(val kind: VoiceKind, val realtime: VoiceKey? = null, val dictation: VoiceKey? = null)

    fun choose(ai: DesktopAi?, realtimeAllowed: Boolean = true): Plan {
        if (ai == null) return Plan(VoiceKind.TypeOnly("Choose an AI first with the AI button."))
        val keys = buildList {
            add(VoiceKey(ai.provider, ai.key, ai.model))
            ai.others.forEach { add(VoiceKey(it.id, it.key, it.model)) }
        }.filter { it.key.isNotBlank() }
        val main = keys.firstOrNull { it.provider == ai.provider }
        if (realtimeAllowed && main != null && realtimeReady(main)) return Plan(VoiceKind.Realtime(main.provider), realtime = main, dictation = dictationKey(keys))
        val stt = dictationKey(keys)
        return if (stt != null) Plan(VoiceKind.Dictation(stt.provider), dictation = stt)
        else Plan(VoiceKind.TypeOnly("Talking needs a key from OpenAI, Gemini or Groq. You can type instead."))
    }

    /** OpenAI's real-time voice takes an API key (not a ChatGPT sign-in); Gemini's takes the Gemini key. */
    fun realtimeReady(k: VoiceKey): Boolean = when (k.provider) {
        "openai" -> k.key.startsWith("sk-")
        "gemini" -> true
        else -> false
    }

    private fun dictationKey(keys: List<VoiceKey>): VoiceKey? =
        keys.firstOrNull { (it.provider == "openai" && it.key.startsWith("sk-")) || it.provider == "groq" || it.provider == "gemini" }
}

/**
 * Speech to text with the user's own key. The sound goes to that provider only, is never written anywhere, and is
 * dropped once the words come back.
 */
class Dictation(private val key: VoiceKey, private val http: HttpClient = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(8)).build()) {
    suspend fun words(pcm16: ByteArray, rate: Int): String? = withContext(Dispatchers.IO) {
        val wav = Wav.of(pcm16, rate)
        runCatching {
            when (key.provider) {
                "gemini" -> gemini(wav)
                else -> openAiStyle(wav)
            }
        }.getOrNull()?.trim()?.takeIf { it.isNotEmpty() }
    }

    private fun openAiStyle(wav: ByteArray): String? {
        val (url, model) = when (key.provider) {
            "groq" -> "https://api.groq.com/openai/v1/audio/transcriptions" to "whisper-large-v3-turbo"
            else -> "https://api.openai.com/v1/audio/transcriptions" to "gpt-4o-mini-transcribe"
        }
        val boundary = "atom-" + UUID.randomUUID()
        val body = ByteArrayOutputStream().apply {
            fun text(s: String) = write(s.toByteArray(Charsets.UTF_8))
            text("--$boundary\r\nContent-Disposition: form-data; name=\"model\"\r\n\r\n$model\r\n")
            text("--$boundary\r\nContent-Disposition: form-data; name=\"response_format\"\r\n\r\njson\r\n")
            text("--$boundary\r\nContent-Disposition: form-data; name=\"file\"; filename=\"speech.wav\"\r\nContent-Type: audio/wav\r\n\r\n")
            write(wav)
            text("\r\n--$boundary--\r\n")
        }.toByteArray()
        val req = HttpRequest.newBuilder(URI(url)).timeout(Duration.ofSeconds(30))
            .header("Authorization", "Bearer ${key.key}")
            .header("Content-Type", "multipart/form-data; boundary=$boundary")
            .POST(HttpRequest.BodyPublishers.ofByteArray(body)).build()
        val r = http.send(req, HttpResponse.BodyHandlers.ofString())
        if (r.statusCode() != 200) return null
        return (Json.parseToJsonElement(r.body()) as? JsonObject)?.get("text")?.let { (it as? JsonPrimitive)?.contentOrNull }
    }

    private fun gemini(wav: ByteArray): String? {
        val model = key.model.takeIf { it.startsWith("gemini") } ?: atom.llm.cloud.Providers.byId("gemini")?.defaultModel ?: return null
        val body = buildJsonObject {
            putJsonArray("contents") {
                add(buildJsonObject {
                    put("role", "user")
                    putJsonArray("parts") {
                        add(buildJsonObject { put("text", "Write down exactly what is said, in the language it is said in. Reply with the words only, nothing else. If nothing is said, reply with nothing.") })
                        add(buildJsonObject { putJsonObject("inline_data") { put("mime_type", "audio/wav"); put("data", Base64.getEncoder().encodeToString(wav)) } })
                    }
                })
            }
        }.toString()
        val url = "https://generativelanguage.googleapis.com/v1beta/models/${model.removePrefix("models/")}:generateContent"
        val req = HttpRequest.newBuilder(URI(url)).timeout(Duration.ofSeconds(30))
            .header("x-goog-api-key", key.key).header("Content-Type", "application/json")
            .POST(HttpRequest.BodyPublishers.ofString(body)).build()
        val r = http.send(req, HttpResponse.BodyHandlers.ofString())
        if (r.statusCode() != 200) return null
        val root = Json.parseToJsonElement(r.body()) as? JsonObject ?: return null
        val parts = ((root["candidates"] as? JsonArray)?.firstOrNull() as? JsonObject)?.get("content")?.let { it as? JsonObject }?.get("parts") as? JsonArray
        return parts?.mapNotNull { ((it as? JsonObject)?.get("text") as? JsonPrimitive)?.contentOrNull }?.joinToString("")
    }
}

/** 16-bit mono PCM as a WAV file in memory. */
object Wav {
    fun of(pcm: ByteArray, rate: Int): ByteArray {
        val out = ByteArrayOutputStream(44 + pcm.size)
        fun int(v: Int) = repeat(4) { out.write((v shr (8 * it)) and 0xFF) }
        fun short(v: Int) = repeat(2) { out.write((v shr (8 * it)) and 0xFF) }
        out.write("RIFF".toByteArray()); int(36 + pcm.size); out.write("WAVE".toByteArray())
        out.write("fmt ".toByteArray()); int(16); short(1); short(1); int(rate); int(rate * 2); short(2); short(16)
        out.write("data".toByteArray()); int(pcm.size); out.write(pcm)
        return out.toByteArray()
    }
}

/**
 * Finding where spoken words start and end in the microphone's sound: loud enough above the room's own level to
 * count as speech, and a pause of [pauseMs] after speech ends the words. Pure, so it is unit-tested.
 */
class Utterances(private val rate: Int, private val pauseMs: Int = 900, private val maxMs: Int = 20_000, private val minMs: Int = 350) {
    private val buf = ByteArrayOutputStream()
    private var speaking = false
    private var quietMs = 0
    private var spokenMs = 0
    private var floor = 300.0

    /** Whether the last chunk had speech in it (the pill shows "Hearing"). */
    var hearing: Boolean = false
        private set

    /** Feeds one chunk of 16-bit mono PCM; returns a finished utterance when one ended with this chunk. */
    fun feed(chunk: ByteArray, n: Int = chunk.size): ByteArray? {
        val ms = n * 1000 / (rate * 2)
        val level = rms(chunk, n)
        val loud = level > maxOf(floor * 2.6, 500.0)
        if (!loud) floor = floor * 0.95 + level * 0.05
        hearing = loud
        if (loud) {
            speaking = true
            quietMs = 0
        } else if (speaking) quietMs += ms
        if (speaking) {
            buf.write(chunk, 0, n)
            spokenMs += ms
        }
        if (speaking && (quietMs >= pauseMs || spokenMs >= maxMs)) {
            val done = buf.toByteArray()
            val long = spokenMs - quietMs >= minMs
            reset()
            return done.takeIf { long }
        }
        return null
    }

    fun reset() {
        buf.reset()
        speaking = false
        quietMs = 0
        spokenMs = 0
        hearing = false
    }

    companion object {
        fun rms(pcm: ByteArray, n: Int = pcm.size): Double {
            var sum = 0.0
            var count = 0
            var i = 0
            while (i + 1 < n) {
                val s = (pcm[i].toInt() and 0xFF) or (pcm[i + 1].toInt() shl 8)
                sum += s.toDouble() * s
                count++
                i += 2
            }
            return if (count == 0) 0.0 else sqrt(sum / count)
        }
    }
}

/** The computer's microphone as 16-bit mono PCM at [rate], resampled when the device wants another rate. Nothing is kept. */
class Mic(val rate: Int) : AutoCloseable {
    private val line: TargetDataLine
    private val deviceRate: Int

    init {
        var opened: Pair<TargetDataLine, Int>? = null
        for (r in listOf(rate, 48_000, 44_100, 16_000)) {
            val fmt = AudioFormat(r.toFloat(), 16, 1, true, false)
            val l = runCatching { AudioSystem.getTargetDataLine(fmt).also { it.open(fmt, r / 5 * 2) } }.getOrNull() ?: continue
            opened = l to r
            break
        }
        val (l, r) = opened ?: throw IllegalStateException("no microphone")
        line = l
        deviceRate = r
        line.start()
    }

    /** Reads about [ms] of sound; an empty array when the microphone stopped. */
    fun read(ms: Int = 100): ByteArray {
        val bytes = deviceRate * 2 * ms / 1000 / 2 * 2
        val buf = ByteArray(bytes)
        var got = 0
        while (got < bytes) {
            val n = line.read(buf, got, bytes - got)
            if (n <= 0) break
            got += n
        }
        val pcm = if (got == bytes) buf else buf.copyOf(got)
        return if (deviceRate == rate) pcm else Pcm.resample(pcm, deviceRate, rate)
    }

    override fun close() {
        runCatching { line.stop() }
        runCatching { line.close() }
    }
}

/** A speaker for the real-time voice's 16-bit mono PCM; [stop] cuts it off at once (the user spoke over it). */
class Speaker(private val rate: Int) : AutoCloseable {
    private var line: SourceDataLine? = null
    private var deviceRate = rate

    @Synchronized
    private fun open(): SourceDataLine? {
        line?.let { return it }
        for (r in listOf(rate, 48_000, 44_100)) {
            val fmt = AudioFormat(r.toFloat(), 16, 1, true, false)
            val l = runCatching { AudioSystem.getSourceDataLine(fmt).also { it.open(fmt, r / 2 * 2) } }.getOrNull() ?: continue
            l.start()
            line = l
            deviceRate = r
            return l
        }
        return null
    }

    fun play(pcm: ByteArray) {
        val l = open() ?: return
        val data = if (deviceRate == rate) pcm else Pcm.resample(pcm, rate, deviceRate)
        l.write(data, 0, data.size - data.size % 2)
    }

    /** Waits until what was written has been heard. */
    fun drain() {
        line?.drain()
    }

    @Synchronized
    fun stop() {
        line?.let { runCatching { it.flush() }; runCatching { it.stop() }; runCatching { it.close() } }
        line = null
    }

    override fun close() = stop()
}

object Pcm {
    /** Linear resampling of 16-bit mono little-endian PCM. */
    fun resample(pcm: ByteArray, from: Int, to: Int): ByteArray {
        val n = pcm.size / 2
        if (n == 0 || from == to) return pcm
        val outN = (n.toLong() * to / from).toInt()
        val out = ByteArray(outN * 2)
        fun sample(i: Int): Int = ((pcm[i * 2].toInt() and 0xFF) or (pcm[i * 2 + 1].toInt() shl 8))
        for (i in 0 until outN) {
            val pos = i.toDouble() * from / to
            val a = pos.toInt().coerceAtMost(n - 1)
            val b = (a + 1).coerceAtMost(n - 1)
            val f = pos - a
            val v = (sample(a) * (1 - f) + sample(b) * f).toInt().coerceIn(-32768, 32767)
            out[i * 2] = (v and 0xFF).toByte()
            out[i * 2 + 1] = (v shr 8 and 0xFF).toByte()
        }
        return out
    }
}

/**
 * The computer's own voice for answers when the AI has no real-time voice: `say` on a Mac, the speech built into
 * Windows, and spd-say or espeak on Linux. Text goes in on the command's input, never through a shell. [stop] cuts it
 * off (the user spoke or typed over it).
 */
class SystemVoice(private val os: String = System.getProperty("os.name").orEmpty()) {
    @Volatile
    private var current: Process? = null

    val available: Boolean by lazy { command() != null }

    private fun command(): List<String>? {
        val o = os.lowercase()
        return when {
            o.contains("mac") -> listOf("say", "-f", "-")
            o.startsWith("windows") -> listOf(
                "powershell", "-NoProfile", "-NonInteractive", "-Command",
                "Add-Type -AssemblyName System.Speech; (New-Object System.Speech.Synthesis.SpeechSynthesizer).Speak([Console]::In.ReadToEnd())",
            )
            else -> listOf("spd-say", "-w", "-e").takeIf { onPath("spd-say") } ?: listOf("espeak-ng", "--stdin").takeIf { onPath("espeak-ng") }
        }
    }

    private fun onPath(name: String) = System.getenv("PATH").orEmpty().split(java.io.File.pathSeparatorChar).any { java.io.File(it, name).canExecute() }

    /** Speaks [text] and returns when it is done or stopped. */
    suspend fun say(text: String): Unit = withContext(Dispatchers.IO) {
        val argv = command() ?: return@withContext
        stop()
        val p = runCatching { ProcessBuilder(argv).redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD).start() }.getOrNull() ?: return@withContext
        current = p
        runCatching { p.outputStream.use { it.write(text.toByteArray(Charsets.UTF_8)) } }
        try {
            p.waitFor()
        } finally {
            if (p.isAlive) p.destroyForcibly()
            if (current === p) current = null
        }
        Unit
    }

    val speaking: Boolean get() = current?.isAlive == true

    fun stop() {
        current?.let { it.descendants().forEach { d -> d.destroyForcibly() }; it.destroyForcibly() }
        current = null
    }
}
