package atom.voice.live

import android.content.Context
import atom.ui.feature.StepState
import atom.voice.asr.VoiceInputState
import atom.voice.audio.MicCapture
import atom.voice.chat.AudioChatController
import atom.voice.chat.AudioChatMachine
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/**
 * Live with the model the user chose for ATOM (any provider, or on-device): the user's words are recognised, sent
 * to a normal ATOM run (which reads the screen and works the phone with its usual tools and approvals), and the
 * answer is spoken. Slower to answer than a real-time voice model, but it works with every model.
 *
 * It keeps listening across the whole session: a quiet spell or a missed word starts listening again, until the
 * user stops it (Stop, holding the pal) or the time is up. It also listens while ATOM works, so the user can add to
 * the request, change it or say "stop" without waiting, and talks over an answer where the phone allows. Each turn
 * tells the model which app is in front, so "open messages" after "open Instagram" means Instagram's messages.
 */
internal class ChatLiveSession(private val context: Context) {
    private val end = CompletableDeferred<LiveState.Ended>()

    suspend fun run(): LiveState.Ended {
        if (!Live.running) return LiveState.Ended(LiveEnd.Stopped)
        if (!MicCapture.hasPermission(context)) return LiveState.Ended(LiveEnd.NoMic)
        Live.stopper = { reason -> end.complete(LiveState.Ended(reason)) }
        // "Hey ATOM" steps aside for the whole session, not only while a turn listens.
        atom.voice.Wake.ownVoiceStarted()
        try {
            return coroutineScope { session() }
        } finally {
            atom.voice.Wake.ownVoiceEnded()
            Live.stopper = null
            Live.talker = null
        }
    }

    private suspend fun CoroutineScope.session(): LiveState.Ended {
        val child = CoroutineScope(coroutineContext + Job(coroutineContext[Job]))
        val chat = AudioChatController(
            context.applicationContext, child, conversationId = null, handsFree = true, speakAnswers = true,
            turnContext = { LiveCamera.turnContext() ?: appContext() },
            listenWhileWorking = true,
            // A second of quiet sends the words: Live answers sooner, and anything said after joins the run.
            maxPauseMs = LIVE_PAUSE_MS,
        )
        Live.talker = { child.launch(kotlinx.coroutines.Dispatchers.Main.immediate) { chat.talkNow() } }
        Live.set(LiveState.On(endsAt = System.currentTimeMillis() + Live.MAX_MS, realtime = false))
        chat.start()

        // What the pal and the Live screen show.
        child.launch {
            combine(chat.ui, chat.voiceState) { ui, voice -> ui to voice }.collect { (ui, voice) ->
                val state = ui.state
                Live.update { on ->
                    on.copy(
                        heard = (ui.partial.takeIf { (state == AudioChatMachine.State.Listening || (state as? AudioChatMachine.State.Thinking)?.listening == true) && it.isNotBlank() } ?: ui.heard).takeLast(SHOWN_CHARS),
                        said = if (state is AudioChatMachine.State.Speaking || state is AudioChatMachine.State.Thinking) ui.answer.takeLast(SHOWN_CHARS) else on.said,
                        doing = if (state is AudioChatMachine.State.Thinking) ui.steps.lastOrNull { it.state == StepState.Running }?.tool else null,
                        speaking = state is AudioChatMachine.State.Speaking,
                        level = if (on.muted) 0f else (voice as? VoiceInputState.Active)?.level ?: 0f,
                    )
                }
                // Keep listening for the whole session; muted stays quiet until unmuted.
                if (!end.isCompleted && !Live.muted && (state is AudioChatMachine.State.Ended || state == AudioChatMachine.State.Ready)) {
                    delay(RELISTEN_MS)
                    if (!end.isCompleted && !Live.muted) {
                        if (chat.ui.value.state is AudioChatMachine.State.Ended) chat.restart() else if (chat.ui.value.state == AudioChatMachine.State.Ready) chat.start()
                    }
                }
            }
        }

        // Tap the pal: mute stops listening (and talking); unmute listens again.
        child.launch {
            Live.state.map { (it as? LiveState.On)?.muted == true }.distinctUntilChanged().collect { muted ->
                if (muted) chat.end() else if (chat.ui.value.state is AudioChatMachine.State.Ended) chat.restart()
            }
        }

        child.launch {
            delay(Live.MAX_MS)
            end.complete(LiveState.Ended(LiveEnd.TimeUp))
        }

        val result = end.await()
        chat.end()
        chat.leave()
        delay(RELEASE_MS) // lets the controller let go of the microphone and stop speaking before its scope ends
        child.coroutineContext[Job]?.cancel()
        return result
    }

    /** Which app the user is in, so a follow-up that names no app ("open messages") stays in it. */
    private suspend fun appContext(): atom.ui.feature.TurnContext? {
        val app = runCatching { Live.host?.foregroundApp() }.getOrNull() ?: return null
        return atom.ui.feature.TurnContext(
            text = "The app open on the phone's screen right now: $app.",
            imageJpeg = null,
            note = "",
            source = "the phone",
        )
    }

    private companion object {
        const val SHOWN_CHARS = 280
        const val RELISTEN_MS = 400L
        const val RELEASE_MS = 300L
        const val LIVE_PAUSE_MS = 1_000L
    }
}
