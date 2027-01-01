package atom.desktop.live

import atom.core.live.GeminiLive
import atom.core.live.LiveEvent
import atom.core.live.LiveProtocol
import atom.core.live.OpenAiRealtime
import atom.core.llm.ToolSpec
import atom.core.tool.schema
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import java.io.ByteArrayOutputStream
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.net.http.WebSocket
import java.nio.ByteBuffer
import java.time.Duration
import java.util.concurrent.CompletionStage
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * Live's voice through the chosen provider's real-time model (OpenAI Realtime or Gemini Live, the same wire formats
 * as the phone's Live, [LiveProtocol]): the microphone goes up, speech comes down, and the user can talk over it. The
 * voice model does the talking; the computer work goes to ATOM's act loop through one tool, computer_do, so what is
 * clicked is chosen by the user's own chat model with the screen in view. What ATOM finishes comes back as a note the
 * voice says in a few words. Sound is streamed and never kept.
 */
class RealtimeVoice(
    private val proto: LiveProtocol,
    private val key: String,
    private val host: Host,
    private val http: HttpClient = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build(),
) {
    interface Host {
        val muted: Boolean
        fun heard(text: String)
        fun said(text: String)
        fun speaking(on: Boolean)
        fun hearing(on: Boolean)
        fun request(text: String, mode: LiveMode)
        fun stopStep()
        fun end()
    }

    private val outgoing = Channel<String>(Channel.UNLIMITED)
    private val generation = AtomicInteger()

    @Volatile
    private var speaker: Speaker? = null

    @Volatile
    private var talking = false

    /** Tells the voice model something from ATOM (a finished step, a question on screen) so it says it briefly. */
    fun note(text: String) {
        outgoing.trySend(proto.note("(ATOM: $text)").toString())
        if (proto === OpenAiRealtime) outgoing.trySend(buildJsonObject { put("type", "response.create") }.toString())
    }

    /** Stops speaking at once (the user typed or pressed Stop). */
    fun hush() {
        generation.incrementAndGet()
        speaker?.stop()
        setTalking(false)
    }

    /** Runs the voice until the session ends (cancellation) or the connection fails (an exception with the reason). */
    suspend fun run(): Unit = coroutineScope {
        val model = withContext(Dispatchers.IO) { model() } ?: error("no real-time model for this key")
        val incoming = Channel<String>(Channel.UNLIMITED)
        val closed = CompletableDeferred<String>()
        val listener = object : WebSocket.Listener {
            private val text = StringBuilder()
            private val bytes = ByteArrayOutputStream()

            override fun onOpen(webSocket: WebSocket) {
                webSocket.request(1)
            }

            override fun onText(webSocket: WebSocket, data: CharSequence, last: Boolean): CompletionStage<*>? {
                text.append(data)
                if (last) {
                    incoming.trySend(text.toString())
                    text.setLength(0)
                }
                webSocket.request(1)
                return null
            }

            override fun onBinary(webSocket: WebSocket, data: ByteBuffer, last: Boolean): CompletionStage<*>? {
                val chunk = ByteArray(data.remaining())
                data.get(chunk)
                bytes.write(chunk)
                if (last) {
                    incoming.trySend(String(bytes.toByteArray(), Charsets.UTF_8))
                    bytes.reset()
                }
                webSocket.request(1)
                return null
            }

            override fun onClose(webSocket: WebSocket, statusCode: Int, reason: String): CompletionStage<*>? {
                closed.complete(reason.ifBlank { "closed ($statusCode)" })
                incoming.close()
                return null
            }

            override fun onError(webSocket: WebSocket, error: Throwable) {
                closed.complete(error.message ?: error.javaClass.simpleName)
                incoming.close()
            }
        }
        val builder = http.newWebSocketBuilder().connectTimeout(Duration.ofSeconds(12))
        proto.headers(key).forEach { (k, v) -> builder.header(k, v) }
        val url = proto.socketUrl(model).replaceFirst("https://", "wss://")
        val ws = withContext(Dispatchers.IO) { builder.buildAsync(URI(url), listener).get(15, TimeUnit.SECONDS) }
        val ready = CompletableDeferred<Unit>()
        val speech = Channel<Pair<Int, ByteArray>>(Channel.UNLIMITED)
        val spk = Speaker(proto.outputRate)
        speaker = spk
        try {
            // One send at a time, in order: the socket takes no second message before the first is out.
            launch(Dispatchers.IO) {
                for (m in outgoing) ws.sendText(m, true).get(10, TimeUnit.SECONDS)
            }
            proto.setup(model, INSTRUCTIONS, TOOLS).forEach { outgoing.trySend(it.toString()) }

            launch {
                for (raw in incoming) {
                    val message = runCatching { Json.parseToJsonElement(raw).jsonObject }.getOrNull() ?: continue
                    for (event in proto.parse(message)) handle(event, ready, speech)
                }
            }
            if (withTimeoutOrNull(CONNECT_MS) { ready.await() } == null) error(if (closed.isCompleted) closed.await() else "the voice model did not answer")

            // The speaker.
            launch(Dispatchers.IO) {
                for ((g, pcm) in speech) {
                    if (g != generation.get()) continue
                    if (pcm.isEmpty()) {
                        spk.drain()
                        if (g == generation.get()) setTalking(false)
                        continue
                    }
                    setTalking(true)
                    spk.play(pcm)
                }
            }

            // The microphone. Without an echo canceller the model would hear itself, so it pauses while ATOM talks.
            launch(Dispatchers.IO) {
                Mic(proto.inputRate).use { mic ->
                    var heard = false
                    while (isActive) {
                        val pcm = mic.read(100)
                        if (pcm.isEmpty()) break
                        val loud = Utterances.rms(pcm) > LOUD
                        if (loud != heard) {
                            heard = loud
                            host.hearing(loud && !host.muted)
                        }
                        if (!host.muted && !talking) outgoing.trySend(proto.audio(pcm).toString())
                    }
                }
            }
            error(closed.await())
        } finally {
            speaker = null
            spk.close()
            outgoing.close()
            speech.close()
            runCatching { ws.abort() }
        }
    }

    private fun handle(event: LiveEvent, ready: CompletableDeferred<Unit>, speech: Channel<Pair<Int, ByteArray>>) {
        when (event) {
            LiveEvent.Ready -> ready.complete(Unit)
            is LiveEvent.Speech -> speech.trySend(generation.get() to event.pcm)
            LiveEvent.TurnDone -> speech.trySend(generation.get() to ByteArray(0))
            LiveEvent.Interrupted -> hush()
            is LiveEvent.Heard -> host.heard(event.text)
            is LiveEvent.Said -> host.said(event.text)
            is LiveEvent.Call -> call(event)
            is LiveEvent.Cancelled -> Unit
            LiveEvent.GoingAway -> Unit
            is LiveEvent.Problem -> if (event.fatal) outgoing.close(IllegalStateException(event.message))
        }
    }

    private fun call(c: LiveEvent.Call) {
        fun arg(k: String) = (c.args[k] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
        val answer = when (c.name) {
            "computer_do" -> {
                val request = arg("request")
                if (request.isEmpty()) {
                    "Say what to do in request."
                } else {
                    host.request(request, if (arg("mode") == "guide") LiveMode.Guide else LiveMode.Do)
                    "ATOM is on it and will tell you when it is done or needs the user. Say in a few words that you are on it."
                }
            }
            "computer_stop" -> {
                host.stopStep()
                "Stopped."
            }
            "end_live" -> {
                host.end()
                "Ending."
            }
            else -> "Unknown tool."
        }
        proto.toolResponse(c.id, c.name, answer, isError = false).forEach { outgoing.trySend(it.toString()) }
    }

    private fun setTalking(on: Boolean) {
        if (talking == on) return
        talking = on
        host.speaking(on)
    }

    /** The live model: OpenAI's is fixed; Gemini's newest is looked up once with the key. */
    private fun model(): String? {
        if (proto === OpenAiRealtime) return OpenAiRealtime.MODEL
        if (proto !== GeminiLive) return null
        cachedGemini?.let { return it }
        val req = HttpRequest.newBuilder(URI(GeminiLive.MODELS_URL)).timeout(Duration.ofSeconds(10)).header(GeminiLive.KEY_HEADER, key).GET().build()
        val r = http.send(req, HttpResponse.BodyHandlers.ofString())
        if (r.statusCode() != 200) return null
        return GeminiLive.pickModel(Json.parseToJsonElement(r.body()).jsonObject).also { cachedGemini = it }
    }

    companion object {
        private const val CONNECT_MS = 12_000L
        private const val LOUD = 900.0

        @Volatile
        private var cachedGemini: String? = null

        /** The protocol for [provider], or null when it has no real-time voice. */
        fun protocolFor(provider: String): LiveProtocol? = when (provider) {
            OpenAiRealtime.provider -> OpenAiRealtime
            GeminiLive.provider -> GeminiLive
            else -> null
        }

        val TOOLS = listOf(
            ToolSpec(
                "computer_do",
                "Hand what the user wants done or shown on the computer to ATOM's hands, which see the screen. Use it for " +
                    "anything on the computer, and for questions about what is on screen, with the user's words in request. " +
                    "mode \"guide\" when the user wants to be shown how (ATOM highlights where to click), else \"do\". " +
                    "A new call replaces the one under way, so use it when the user changes the request too.",
                schema {
                    string("request", "The user's request in their own words", required = true)
                    string("mode", "do or guide", enum = listOf("do", "guide"))
                },
            ),
            ToolSpec("computer_stop", "Stop what ATOM is doing on the computer now (the user said stop or wait).", schema { }),
            ToolSpec("end_live", "End this live session when the user says goodbye or that they are done. Say a short goodbye first.", schema { }),
        )

        val INSTRUCTIONS = """
            You are ATOM's voice, live on the user's computer. The user talks to you while ATOM works the computer or shows
            them where to click. You do not see the screen yourself; ATOM's hands do.
            - For anything to do, find or show on the computer, and any question about what is on screen, call computer_do
              with the user's words. If the user changes their mind, call computer_do again with the new request.
            - If the user says stop or wait, call computer_stop.
            - Messages in brackets starting with "ATOM:" come from ATOM, not the user: pass them on in a few words.
            - Keep every reply to one short sentence, like a friend next to them. The user's language. No lists.
            - Never say you did something on the computer unless ATOM said so.
            - You cannot approve payments, deletions, sends or posts: the user answers those on screen by clicking.
        """.trimIndent()
    }
}
