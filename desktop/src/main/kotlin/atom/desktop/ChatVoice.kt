package atom.desktop

import atom.desktop.live.Dictation
import atom.desktop.live.LivePermissions
import atom.desktop.live.LiveProblem
import atom.desktop.live.Mic
import atom.desktop.live.Utterances
import atom.desktop.live.VoiceKey
import atom.desktop.live.VoicePlan
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.ByteArrayOutputStream

/** Sound in for a spoken message: [read] gives about [ms] of 16-bit mono PCM, or nothing once the microphone stopped. */
interface SoundIn : AutoCloseable {
    fun read(ms: Int): ByteArray
}

/**
 * Speaking a message into the chat box instead of typing it. The microphone button starts listening; a pause after
 * the words, a second tap or a minute stops it. The words come back from speech to text with a key the user already
 * has (OpenAI, Groq or Gemini, the chosen AI's first) and go into the box, to read over and send with Enter: nothing
 * is sent on its own. The sound goes only to that provider, is never written anywhere, and is dropped once the words
 * come back.
 */
class ChatVoice(
    private val scope: CoroutineScope,
    private val openMic: (rate: Int) -> SoundIn = { rate ->
        val mic = Mic(rate)
        object : SoundIn {
            override fun read(ms: Int) = mic.read(ms)
            override fun close() = mic.close()
        }
    },
    private val dictate: suspend (VoiceKey, ByteArray, Int) -> String? = { key, pcm, rate -> Dictation(key).words(pcm, rate) },
    /** What keeps the microphone from working (no permission, a Mac package without the microphone line), or null. */
    private val micProblem: () -> LiveProblem? = {
        LivePermissions.check().firstOrNull { !LivePermissions.micOk(listOf(it)) }
    },
    private val pauseMs: Int = 1_800,
    private val maxMs: Int = 60_000,
) {
    enum class Phase { Idle, Listening, Writing }

    /** [hearing]: the last bit of sound had speech in it, so the button can pulse with the voice. */
    data class State(val phase: Phase = Phase.Idle, val hearing: Boolean = false)

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state.asStateFlow()

    @Volatile
    private var stopAsked = false

    /**
     * Starts listening with [ai]'s keys, or stops when already listening (the words heard so far are still written
     * down). [words] gets the words; [note] gets a plain problem to show in the chat.
     */
    fun toggle(ai: DesktopAi?, words: (String) -> Unit, note: (String) -> Unit) {
        when (_state.value.phase) {
            Phase.Listening -> {
                stopAsked = true
                return
            }
            Phase.Writing -> return
            Phase.Idle -> Unit
        }
        if (ai == null) {
            note(NO_AI)
            return
        }
        val key = VoicePlan.choose(ai, realtimeAllowed = false).dictation
        if (key == null) {
            note(NO_KEY)
            return
        }
        micProblem()?.let {
            note("${it.what} ${it.fix}")
            return
        }
        stopAsked = false
        _state.value = State(Phase.Listening)
        scope.launch(Dispatchers.IO) {
            val mic = runCatching { openMic(RATE) }.getOrElse {
                _state.value = State()
                note(NO_MIC)
                return@launch
            }
            val pcm = try {
                record(mic)
            } finally {
                runCatching { mic.close() }
            }
            if (pcm == null) {
                _state.value = State()
                note(NOTHING_HEARD)
                return@launch
            }
            _state.value = State(Phase.Writing)
            val text = runCatching { dictate(key, pcm, RATE) }.getOrNull()?.trim()
            _state.value = State()
            if (text.isNullOrEmpty()) note(NOT_CAUGHT) else words(text)
        }
    }

    /** Stops listening, as the second tap does. */
    fun stop() {
        stopAsked = true
    }

    /** Records until a pause after speech, a stop or [maxMs]; null when no speech was heard at all. */
    private fun record(mic: SoundIn): ByteArray? {
        val all = ByteArrayOutputStream()
        val cut = Utterances(RATE, pauseMs = pauseMs, maxMs = maxMs)
        var heard = false
        var ms = 0
        while (!stopAsked && ms < maxMs) {
            val chunk = mic.read(CHUNK_MS)
            if (chunk.isEmpty()) break
            ms += chunk.size * 1000 / (RATE * 2)
            all.write(chunk)
            val done = cut.feed(chunk)
            if (cut.hearing) heard = true
            _state.update { if (it.phase == Phase.Listening) it.copy(hearing = cut.hearing) else it }
            if (done != null) return done
        }
        return if (heard) all.toByteArray() else null
    }

    companion object {
        const val RATE = 16_000
        private const val CHUNK_MS = 100
        const val NO_AI = "Choose an AI first, then you can talk to ATOM."
        const val NO_KEY = "Talking needs a key from OpenAI, Gemini or Groq. Add one on the AI page, or type instead."
        const val NO_MIC = "ATOM couldn't open the microphone. Check that one is connected and allowed, or type instead."
        const val NOTHING_HEARD = "ATOM didn't hear anything. Tap the microphone and speak, or type instead."
        const val NOT_CAUGHT = "ATOM didn't catch the words. Try again a little closer to the microphone."
    }
}
