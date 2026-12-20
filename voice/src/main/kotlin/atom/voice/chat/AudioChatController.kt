package atom.voice.chat

import android.content.Context
import atom.ui.feature.Atom
import atom.ui.feature.HostRun
import atom.ui.feature.HostStep
import atom.ui.feature.RunPhase
import atom.ui.feature.RunSource
import atom.voice.asr.VoiceEnd
import atom.voice.asr.VoiceInput
import atom.voice.asr.VoiceInputOptions
import atom.voice.asr.VoiceInputState
import atom.voice.speech.EndpointDetector
import atom.voice.speech.Speech
import atom.voice.speech.SpeechError
import atom.voice.tts.ReadAloud
import atom.voice.tts.ReadAloudSource
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** Everything the audio-chat screen shows. */
data class AudioChatUi(
    val state: AudioChatMachine.State = AudioChatMachine.State.Ready,
    val handsFree: Boolean = true,
    /** Live text while the user talks. */
    val partial: String = "",
    /** Last thing the user said. */
    val heard: String = "",
    /** The answer streaming in (or the last answer). */
    val answer: String = "",
    val steps: List<HostStep> = emptyList(),
    val speechError: SpeechError? = null,
    val runError: String? = null,
    val conversationId: String? = null,
    val bargeInByVoice: Boolean = false,
)

/**
 * Runs the hands-free loop for one visible screen: [AudioChatMachine] decides, this performs its effects with
 * [VoiceInput], [Atom.host] and [ReadAloud]. Effects run strictly in order on one coroutine so the microphone
 * and the player are never fighting. Never outlives the screen: [leave] releases everything.
 */
class AudioChatController(
    private val context: Context,
    private val scope: CoroutineScope,
    conversationId: String?,
    /** Live mode always talks hands-free and speaks its answers, whatever the audio chat settings say. */
    handsFree: Boolean? = null,
    speakAnswers: Boolean? = null,
    /** What goes with each spoken turn besides the words (Live's camera picture), or null for nothing. */
    private val turnContext: (suspend () -> atom.ui.feature.TurnContext?)? = null,
    /** Live: keep listening while ATOM works, so the user can talk over it ([AudioChatMachine]). */
    private val listenWhileWorking: Boolean = false,
    /**
     * Live: the longest pause in speech before the words go to ATOM, shorter than the setting's when set. Words
     * that come after it still reach the run, since Live keeps listening while ATOM works.
     */
    private val maxPauseMs: Long? = null,
) {
    private val config get() = Speech.config.value
    private var machine = AudioChatMachine(
        handsFree = handsFree ?: config.audioChatHandsFree,
        speakAnswers = speakAnswers ?: config.audioChatSpeakAnswers,
        listenWhileWorking = listenWhileWorking,
    )
    private val voice = VoiceInput(context, scope)
    private val effects = Channel<List<AudioChatMachine.Effect>>(Channel.UNLIMITED)

    private val mutableUi = MutableStateFlow(
        AudioChatUi(
            handsFree = machine.handsFree,
            conversationId = conversationId,
            bargeInByVoice = config.audioChatBargeIn && BargeInMonitor.supported(),
        ),
    )
    val ui: StateFlow<AudioChatUi> = mutableUi.asStateFlow()

    /** Live input level while listening, output level while speaking (drives the orb). */
    val voiceState: StateFlow<VoiceInputState> get() = voice.state

    private var runWatch: Job? = null
    private var speakJob: Job? = null
    private var monitorJob: Job? = null
    private var workListen: Job? = null

    /** Empty listening turns in a row while ATOM works; each waits a little longer before the next. */
    private var quietTurns = 0
    private val audio = context.getSystemService(android.media.AudioManager::class.java)

    init {
        scope.launch { for (batch in effects) batch.forEach { perform(it) } }
        scope.launch {
            voice.state.collect { s ->
                when (s) {
                    is VoiceInputState.Active -> mutableUi.update { it.copy(partial = s.partial, speechError = null) }
                    is VoiceInputState.Failed -> if (machine.state == AudioChatMachine.State.Listening || machine.listeningWhileWorking) {
                        mutableUi.update { it.copy(speechError = s.error) }
                        dispatch(AudioChatMachine.Event.RecognitionFailed(s.error.name))
                    }
                    VoiceInputState.Idle -> Unit
                }
            }
        }
    }

    fun start() = dispatch(AudioChatMachine.Event.Start)
    fun press() = dispatch(AudioChatMachine.Event.Press)
    fun release() = dispatch(AudioChatMachine.Event.Release)
    fun tap() = dispatch(AudioChatMachine.Event.Interrupt)
    fun talkNow() = if (machine.state is AudioChatMachine.State.Ended) restart() else dispatch(AudioChatMachine.Event.TalkNow)
    fun end() = dispatch(AudioChatMachine.Event.EndByUser)
    fun onScreenOff() = dispatch(AudioChatMachine.Event.ScreenOff)
    fun leave() = dispatch(AudioChatMachine.Event.Leave)

    /** Starts a new session after it ended (silence, screen off). */
    fun restart() {
        if (machine.state is AudioChatMachine.State.Ended) {
            val fresh = AudioChatMachine(machine.handsFree, machine.speakAnswers, listenWhileWorking = listenWhileWorking)
            replaceMachine(fresh)
            dispatch(AudioChatMachine.Event.Start)
        }
    }

    fun setHandsFree(handsFree: Boolean) {
        Speech.update { it.copy(audioChatHandsFree = handsFree) }
        mutableUi.update { it.copy(handsFree = handsFree) }
        dispatch(AudioChatMachine.Event.ModeChanged(handsFree))
        if (handsFree && machine.state == AudioChatMachine.State.Ready) dispatch(AudioChatMachine.Event.Start)
    }

    fun setSpeakAnswers(speak: Boolean) {
        Speech.update { it.copy(audioChatSpeakAnswers = speak) }
        machine.speakAnswers = speak
    }

    private fun replaceMachine(next: AudioChatMachine) {
        machine = next
    }

    private fun dispatch(event: AudioChatMachine.Event) {
        val out = machine.handle(event)
        mutableUi.update { it.copy(state = machine.state) }
        if (out.isNotEmpty()) effects.trySend(out)
    }

    private suspend fun perform(effect: AudioChatMachine.Effect) {
        when (effect) {
            is AudioChatMachine.Effect.Listen -> listen(effect.noSpeechTimeoutMs)
            AudioChatMachine.Effect.FinishListening -> voice.finish()
            AudioChatMachine.Effect.CancelListening -> {
                workListen?.cancel()
                voice.cancel()
            }
            is AudioChatMachine.Effect.Send -> send(effect.text)
            is AudioChatMachine.Effect.Steer -> steer(effect.text)
            AudioChatMachine.Effect.ListenWhileWorking -> listenWhileWorking()
            AudioChatMachine.Effect.ListenNow -> listenWhileWorking(now = true)
            AudioChatMachine.Effect.StopRun -> {
                workListen?.cancel()
                runWatch?.cancel()
                ui.value.conversationId?.let { id ->
                    runCatching { Atom.host.stop(id) }
                    // Words said before "stop" that the run had not read yet must not come back in the next turn.
                    if (listenWhileWorking) runCatching { Atom.host.clearQueued(id) }
                }
            }
            is AudioChatMachine.Effect.Speak -> speak(effect.text)
            AudioChatMachine.Effect.StopSpeaking -> stopSpeaking()
            is AudioChatMachine.Effect.ShowError -> Unit // surfaced through ui.speechError / ui.runError
            AudioChatMachine.Effect.ReleaseAll -> {
                workListen?.cancel()
                voice.release()
                stopSpeaking()
                runWatch?.cancel()
            }
        }
    }

    /**
     * Opens the microphone again while ATOM works (Live). It waits while the phone plays sound (a video in the app
     * ATOM opened), and drops a turn when sound starts during it, so what a video says is never taken as the user's
     * words. [now]: the user asked to talk (the assistant gesture), so it listens at once whatever plays.
     */
    private fun listenWhileWorking(now: Boolean = false) {
        if (now && voice.isActive) return
        workListen?.cancel()
        workListen = scope.launch {
            if (!now) {
                kotlinx.coroutines.delay(minOf(WORK_RELISTEN_MS shl quietTurns.coerceAtMost(4), WORK_RELISTEN_MAX_MS))
                while (machine.listeningWhileWorking && mediaPlaying()) kotlinx.coroutines.delay(MEDIA_POLL_MS)
            }
            if (!machine.listeningWhileWorking) return@launch
            listen(noSpeechTimeoutMs = WORK_TURN_MS, working = true)
            if (now) return@launch
            kotlinx.coroutines.delay(MEDIA_POLL_MS)
            while (voice.isActive && machine.listeningWhileWorking) {
                if (mediaPlaying()) {
                    voice.cancel()
                    mutableUi.update { it.copy(partial = "") }
                    listenWhileWorking()
                    return@launch
                }
                kotlinx.coroutines.delay(MEDIA_POLL_MS / 2)
            }
        }
    }

    private fun mediaPlaying(): Boolean = runCatching { audio?.isMusicActive == true }.getOrDefault(false)

    private fun listen(noSpeechTimeoutMs: Long?, working: Boolean = false) {
        if (working) {
            mutableUi.update { it.copy(partial = "", speechError = null) }
        } else {
            mutableUi.update { it.copy(partial = "", speechError = null, runError = null) }
        }
        val handsFree = machine.handsFree
        val options = VoiceInputOptions(
            pauseMs = if (handsFree) {
                EndpointDetector.pauseFor(config.autoSendPause, handsFree = true)?.let { p -> maxPauseMs?.let { minOf(p, it) } ?: p }
            } else {
                null
            },
            noSpeechTimeoutMs = noSpeechTimeoutMs,
        )
        voice.start(options) { result ->
            if (result.text.isBlank()) {
                if (working) quietTurns++
                dispatch(AudioChatMachine.Event.NoSpeech(if (result.end == VoiceEnd.NoSpeech) result.listenedMs else 0))
            } else {
                quietTurns = 0
                if (working) {
                    mutableUi.update { it.copy(heard = result.text, partial = "") }
                } else {
                    mutableUi.update { it.copy(heard = result.text, partial = "", answer = "", steps = emptyList()) }
                }
                dispatch(AudioChatMachine.Event.Heard(result.text))
            }
        }
    }

    /**
     * Words said while ATOM works: they join the run under way at its next step, the way a message typed during a
     * run does. When the run has just finished, they start the next turn in the same conversation instead.
     */
    private suspend fun steer(text: String) {
        val host = runCatching { Atom.host }.getOrNull() ?: return
        val id = ui.value.conversationId
        val active = id != null && host.runs.value.firstOrNull { it.conversationId == id }?.phase?.active == true
        if (id != null && active) {
            runCatching { host.steer(id, text) }
        } else {
            // The run had just finished: the words start the next turn, through the machine so an answer being
            // spoken stops first and the new turn's answer is spoken.
            dispatch(AudioChatMachine.Event.Said(text))
        }
    }

    private suspend fun send(text: String) {
        runWatch?.cancel()
        quietTurns = 0
        val host = runCatching { Atom.host }.getOrNull()
        if (host == null) {
            fail("ATOM is not ready")
            return
        }
        val existing = ui.value.conversationId
        val before = existing?.let { id -> host.runs.value.firstOrNull { it.conversationId == id } }
        val extra = runCatching { turnContext?.invoke() }.getOrNull()
        val id = runCatching {
            if (extra != null) host.start(text, existing, RunSource.Voice, extra) else host.start(text, existing, RunSource.Voice)
        }.getOrNull()
            ?: existing?.also { runCatching { host.steer(it, text) } }
        if (id == null) {
            fail("Could not start")
            return
        }
        mutableUi.update { it.copy(conversationId = id) }
        runWatch = scope.launch {
            val runs = host.runs.map { list -> list.firstOrNull { it.conversationId == id } }
            launch {
                runs.collect { run -> if (run != null && run !== before) mutableUi.update { it.copy(answer = run.text, steps = run.steps.takeLast(3)) } }
            }
            var after: HostRun? = before
            var finished: HostRun
            while (true) {
                finished = runs.first { run -> run != null && run !== after && !run.phase.active }!!
                // Words said while it worked that the run had no time to read run next, as a new turn in the same
                // conversation: follow that turn instead of speaking an answer the user has already moved on from.
                if (!finished.followUp) break
                after = withTimeoutOrNull(FOLLOW_UP_WAIT_MS) { runs.first { run -> run != null && run.phase.active } } ?: break
            }
            when (finished.phase) {
                RunPhase.Done -> dispatch(AudioChatMachine.Event.AnswerReady(finished.text))
                else -> {
                    mutableUi.update { it.copy(runError = finished.error ?: finished.phase.name) }
                    dispatch(AudioChatMachine.Event.RunFailed(finished.error ?: finished.phase.name))
                }
            }
            coroutineContext[Job]?.children?.forEach { it.cancel() }
        }
    }

    private companion object {
        const val WORK_RELISTEN_MS = 250L
        const val WORK_RELISTEN_MAX_MS = 4_000L
        const val MEDIA_POLL_MS = 1_000L
        const val FOLLOW_UP_WAIT_MS = 5_000L

        /** A listening turn while ATOM works ends after this long without speech, then starts again. */
        const val WORK_TURN_MS = 30_000L
    }

    private fun fail(message: String) {
        mutableUi.update { it.copy(runError = message) }
        dispatch(AudioChatMachine.Event.RunFailed(message))
    }

    private fun speak(text: String) {
        monitorJob?.cancel() // never two monitors on the microphone
        val monitor = if (ui.value.bargeInByVoice) {
            scope.launch {
                runCatching { BargeInMonitor.listen(context) { scope.launch { dispatch(AudioChatMachine.Event.Interrupt) } } }
            }
        } else {
            null
        }
        monitorJob = monitor
        speakJob = scope.launch {
            ReadAloud.speakAndWait(text, ReadAloudSource.AudioChat)
            // The answer is over: the barge-in monitor lets go of the microphone before the next turn listens.
            monitor?.cancelAndJoin()
            if (monitorJob === monitor) monitorJob = null
            dispatch(AudioChatMachine.Event.SpeakingDone)
        }
    }

    private suspend fun stopSpeaking() {
        monitorJob?.cancelAndJoin()
        monitorJob = null
        speakJob?.cancel()
        speakJob = null
        if ((ReadAloud.state.value as? atom.voice.tts.ReadAloudState.Speaking)?.source == ReadAloudSource.AudioChat ||
            (ReadAloud.state.value as? atom.voice.tts.ReadAloudState.Preparing)?.source == ReadAloudSource.AudioChat
        ) {
            ReadAloud.stop()
        }
    }
}
