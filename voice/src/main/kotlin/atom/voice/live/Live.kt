package atom.voice.live

import atom.core.live.GeminiLive
import atom.core.live.LiveProtocol
import atom.core.live.OpenAiRealtime
import atom.core.llm.ToolSpec
import atom.core.tool.ToolResult
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.json.JsonObject

/**
 * Live mode: the user talks, ATOM watches the screen and works the phone while it talks back. The voice module owns
 * the session (microphone, speech, the connection); the app gives it the screen and the phone tools through
 * [LiveHost], with the same approvals a chat run has.
 */
object Live {
    /** How long one session may last; it ends on its own after this. */
    const val MAX_MS = 10 * 60 * 1000L

    @Volatile
    var host: LiveHost? = null

    private val _state = MutableStateFlow<LiveState>(LiveState.Off)
    val state: StateFlow<LiveState> = _state.asStateFlow()

    internal fun set(s: LiveState) {
        _state.value = s
    }

    internal fun update(change: (LiveState.On) -> LiveState.On) {
        while (true) {
            val now = _state.value as? LiveState.On ?: return
            if (_state.compareAndSet(now, change(now))) return
        }
    }

    /** Set by the running session; ends it for the given reason (the user stopped it, or it went quiet). */
    @Volatile
    internal var stopper: ((LiveEnd) -> Unit)? = null

    /** Set by a session with the user's own model: stop talking and listen now. */
    @Volatile
    internal var talker: (() -> Unit)? = null

    /**
     * The user wants to say something now (the phone's assistant gesture while Live is on): ATOM stops talking and
     * listens, and an unmuted session keeps listening, instead of the typing panel opening over Live. False when
     * Live is off, so the gesture works as usual.
     */
    fun talkNow(): Boolean {
        if (!running) return false
        if (muted) toggleMute()
        talker?.invoke()
        return true
    }

    val running: Boolean get() = state.value is LiveState.Connecting || state.value is LiveState.On

    /** Starts a session (the screen calls this while ATOM is in front, as Android requires for the microphone). */
    fun start(context: android.content.Context) {
        if (running) return
        set(LiveState.Connecting)
        val intent = android.content.Intent(context, LiveService::class.java)
        try {
            context.startForegroundService(intent)
        } catch (e: RuntimeException) {
            set(LiveState.Ended(LiveEnd.Failed, e.javaClass.simpleName))
        }
    }

    /** Shows why a session could not start (no microphone permission). */
    fun stopWith(reason: LiveEnd) {
        if (!running) set(LiveState.Ended(reason))
    }

    /** The real-time voice for the provider of the model the user chose, or null to use ATOM's own speech. */
    fun realtimeFor(provider: String?): LiveProtocol? = when (provider) {
        GeminiLive.provider -> GeminiLive
        OpenAiRealtime.provider -> OpenAiRealtime
        else -> null
    }

    /**
     * "Go live", "start Live mode", "Hey ATOM, live please": words that open Live itself instead of asking the
     * model, so saying them to "Hey ATOM" switches to Live at once.
     */
    fun isStartCommand(text: String): Boolean {
        val t = text.lowercase().replace(PUNCTUATION, " ").replace(SPACES, " ").trim()
        return t.isNotEmpty() && START.matches(t)
    }

    private val PUNCTUATION = Regex("[.,!?;:]")
    private val SPACES = Regex("\\s+")
    private val START = Regex(
        "(?:hey )?(?:atom )?(?:please )?(?:(?:let'?s |lets )?go|start|open|turn on|begin|switch to)? ?(?:a |the )?" +
            "(?:atom )?live(?: mode| session)?(?: please| now)?",
    )

    /** Mutes or unmutes the microphone of the running session. */
    fun toggleMute() = update { it.copy(muted = !it.muted, level = 0f) }

    val muted: Boolean get() = (state.value as? LiveState.On)?.muted == true

    fun stop() = end(LiveEnd.Stopped)

    /** Ends the running session for [reason]. */
    internal fun end(reason: LiveEnd) {
        stopper?.invoke(reason) ?: run { if (running) set(LiveState.Ended(reason)) }
    }
}

/** What the on-screen pixel Lumen shows for [s]; null when nothing should be on screen. */
fun palMood(s: LiveState): atom.ui.components.PalMood? = when (s) {
    LiveState.Off -> null
    LiveState.Connecting -> atom.ui.components.PalMood.Working
    is LiveState.On -> when {
        s.muted -> atom.ui.components.PalMood.Muted
        s.doing != null -> atom.ui.components.PalMood.Working
        s.speaking -> atom.ui.components.PalMood.Talking
        else -> atom.ui.components.PalMood.Listening
    }
    is LiveState.Ended -> if (s.reason.normal) atom.ui.components.PalMood.Done else atom.ui.components.PalMood.NeedsYou
}

sealed interface LiveState {
    data object Off : LiveState
    data object Connecting : LiveState

    /** [heard]: the user's last words; [said]: ATOM's; [doing]: the phone action under way, if any. */
    data class On(
        val endsAt: Long,
        val heard: String = "",
        val said: String = "",
        val doing: String? = null,
        val speaking: Boolean = false,
        /** The user muted the microphone: ATOM hears nothing until unmuted. */
        val muted: Boolean = false,
        /** Microphone loudness 0..1, for the pal's glow. */
        val level: Float = 0f,
        /** Gemini's real-time voice (true) or the user's chosen model through ATOM's own speech (false). */
        val realtime: Boolean = false,
    ) : LiveState

    /** Why the last session ended, shown until the next one starts. */
    data class Ended(val reason: LiveEnd, val detail: String? = null) : LiveState
}

/** [Quiet]: nobody spoke and nothing happened for [LiveIdle.QUIET_MS], so the session let go of the microphone. */
enum class LiveEnd {
    Stopped, TimeUp, Quiet, NoKey, NoMic, NoModel, Failed;

    /** An ordinary end, not a problem to show. */
    val normal: Boolean get() = this == Stopped || this == TimeUp || this == Quiet
}

interface LiveHost {
    /** The screen as a JPEG, about [maxSide] pixels on its long side; see [LiveFrame]. */
    suspend fun frame(maxSide: Int): LiveFrame

    /**
     * The provider of the model the user chose for ATOM ("gemini", "openai", "deepseek"..., "on-device"), or null.
     * Live follows it: Gemini talks in real time; every other model works through ATOM's own speech.
     */
    suspend fun chatProvider(): String? = null

    /**
     * The name of the app the user has in front ("Instagram"), so Live with the user's own model knows where a
     * follow-up like "open messages" belongs; null on ATOM itself, a private app, or when phone control is off.
     */
    suspend fun foregroundApp(): String? = null

    /** The phone tools the model may call in a live session. */
    suspend fun tools(): List<ToolSpec>

    /**
     * Runs one tool with the approvals a chat run has. Nobody can tap an approval mid-conversation, so a call that
     * would ask (paying, deleting, a message to someone the user did not name) is declined and the result says to
     * ask the user to do it. [userWords]: what the user said this session.
     */
    suspend fun call(name: String, args: JsonObject, userWords: String): ToolResult

    /** Called once when the session ends, to let go of the phone. */
    fun ended() {}

    /** Opens the Live screen (the notification's tap). */
    fun screenIntent(context: android.content.Context): android.content.Intent? = null

    /** Opens the Live screen and starts a session there ("go live" said to "Hey ATOM"). */
    fun startIntent(context: android.content.Context): android.content.Intent? = null
}

sealed interface LiveFrame {
    class Image(val jpeg: ByteArray) : LiveFrame

    /** The app on screen blocks screenshots (banking, passwords): nothing of it is sent. */
    data object Private : LiveFrame

    /** No new frame this time (screenshots are rate-limited); the last one still stands. */
    data object Same : LiveFrame

    /** The screen is off or locked, or ATOM's phone control is off. */
    data object Unavailable : LiveFrame
}
