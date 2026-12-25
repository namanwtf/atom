package atom.overlay.hey

import android.animation.ValueAnimator
import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.res.Configuration
import android.os.SystemClock
import android.view.View
import android.view.WindowManager.LayoutParams
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import atom.overlay.Overlay
import atom.overlay.OverlayMessage
import atom.overlay.OverlayRuntime
import atom.overlay.R
import atom.overlay.RunHub
import atom.overlay.assistant.AutoSpeak
import atom.overlay.run.CapsuleStatus
import atom.overlay.run.RunOverlays
import atom.overlay.ui.Markdown
import atom.overlay.window.CardWindow
import atom.overlay.window.OverlayWindow
import atom.overlay.window.Windows
import atom.ui.feature.HostApproval
import atom.ui.feature.HostRun
import atom.ui.feature.RunPhase
import atom.ui.feature.RunSource
import atom.ui.components.AtomGlass
import atom.ui.feature.TurnContext
import atom.voice.Wake
import atom.voice.WakePresenter
import atom.voice.speech.Speech
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.roundToInt

/**
 * "Hey ATOM" on screen: a light around the screen edges and a panel at the bottom while ATOM listens (with the
 * words as they are recognised), then while it works where the user is, then its result.
 *
 * The command runs in place, like a bubble run: nothing opens unless the user taps the panel. Once the run uses
 * the screen, the overlay steps aside (the run capsule at the top shows the step, approvals and Stop, and the agent
 * reads and taps the app, not the overlay); the result comes back here. Without "display over other apps", or
 * over the lock screen, it declines and the command opens ATOM as before.
 *
 * "Hey ATOM" within a few minutes of a command continues that conversation (and steers its job while it still runs),
 * like talking to someone who is still in the room; the panel's "New chat" starts a new one instead.
 *
 * Cost: the two windows exist only while something shows. The light moves only while listening (at most the
 * capture's 10 s) and while ATOM thinks in place (at most 45 s); otherwise it is drawn once and requests no frames. No service, wake lock or polling; the one
 * timer is the short fade. Main thread only.
 */
object HeyAtomOverlay : WakePresenter {
    /** The machine's stage. */
    internal var stage by mutableStateOf<HeyStage>(HeyStage.Hidden)
        private set

    /** The stage the windows draw; it keeps the last visible one while they fade out. */
    internal var shown by mutableStateOf<HeyStage>(HeyStage.Hidden)
        private set
    internal var leaving by mutableStateOf(false)
        private set

    /** Voice loudness 0..1 while listening. */
    internal var level by mutableFloatStateOf(0f)
        private set

    /** Counts new recognised words while listening; each one sends a wave through the light. */
    internal var wordsTick by mutableIntStateOf(0)
        private set

    /** False under "Remove animations": a still border, no fades. */
    internal var motion by mutableStateOf(true)
        private set
    internal var panelMode by mutableStateOf(HeyPanel.None)
        private set

    /** Navigation bar height in px, kept clear below the panel. */
    internal var bottomInset by mutableFloatStateOf(0f)
        private set

    /**
     * What was on screen at the wake word, for this command only (null: none, or not usable). [screenUse] is the
     * panel chip's switch for this request.
     */
    internal var screen by mutableStateOf<HeyScreen?>(null)
        private set
    internal var screenUse by mutableStateOf(true)
        private set

    /** The chat bar's text while the user types. */
    internal var draft by mutableStateOf("")

    /** What screen context the latest command took along, for the debug hook ("none" or its size). */
    private var sentScreen: String? = null

    /** The screen is being read: the windows wait, so ATOM's own overlay is never in what is read. */
    private var holding = false
    private var captureJob: Job? = null

    /** A debug sample is on screen: no capture, run or timer behind it. */
    private var sample = false
    private var glow: OverlayWindow? = null
    private var panel: CardWindow? = null
    private var cardHeight = 0
    private var removeConfigListener: (() -> Unit)? = null
    private var screenReceiver: BroadcastReceiver? = null

    /** The card follows the system theme: a light or a dark glass. */
    internal var dark by mutableStateOf(true)
        private set

    /** True while the card's glass blurs what is behind (otherwise its tint is nearly opaque). */
    internal var blurred by mutableStateOf(false)
        private set

    /** Screen height in px, for the card's height cap. */
    internal var screenHeight by mutableFloatStateOf(0f)
        private set

    /** The keyboard's height in px while it is open under the card (0: closed); the card's height cap leaves room for it. */
    internal var keyboardHeight by mutableFloatStateOf(0f)
        private set

    /** Asks the accessibility service where the keyboard is, for phones that do not tell the card. */
    private var keyboardWatch: Job? = null

    /** The conversation's last turns, shown in the card once a command has an answer (newest last). */
    internal var turns by mutableStateOf<List<OverlayMessage>>(emptyList())
        private set
    private var timer: Job? = null
    private var exit: Job? = null

    /** True while this overlay's answer may still be read aloud; it stops when the panel goes or a new capture starts. */
    private var reading = false

    /**
     * The conversation "Hey ATOM" ran last and when it was last active (elapsedRealtime): the next "Hey ATOM" continues
     * it (see [HeyMachine.followUp]), so a reply or a correction is not a new chat.
     */
    private var lastConversation: String? = null
    private var lastActiveAt = 0L

    // ------------------------------------------------------------------ WakePresenter (the "Hey ATOM" service)

    override fun onWake(): Boolean {
        if (!OverlayRuntime.ready || !Windows.canDrawOverlays() || keyguardLocked()) return false
        if (Windows.appOverlay() == null) return false
        stopReading()
        sample = false
        motion = animationsOn()
        level = 0f
        captureScreen()
        val follow = followUp()
        apply(HeyEvent.Wake(follow))
        if (panel == null && !holding) { // the window could not be added: the command opens ATOM as before
            reset()
            return false
        }
        if (follow != null) loadTranscript(follow)
        return true
    }

    /**
     * The run capsule's Talk: listens (without the wake word) for words to [conversationId]'s running job, which steer
     * it, as "Hey ATOM" does while that job runs. False when "Hey ATOM" is off or the overlay cannot show.
     */
    fun talkTo(conversationId: String): Boolean {
        if (!OverlayRuntime.ready || !Windows.canDrawOverlays() || keyguardLocked() || Windows.appOverlay() == null) return false
        if (stage is HeyStage.Listening || stage is HeyStage.Heard) return false
        if (!Wake.listenAgain()) return false
        stopReading()
        sample = false
        captureJob?.cancel()
        captureJob = null
        holding = false
        // The job reads the screen itself; nothing is captured here.
        screen = null
        motion = animationsOn()
        level = 0f
        lastConversation = conversationId
        lastActiveAt = SystemClock.elapsedRealtime()
        apply(HeyEvent.Wake(conversationId))
        if (panel == null) {
            Wake.cancelCapture()
            reset()
            return false
        }
        loadTranscript(conversationId)
        return true
    }

    /** The conversation this "Hey ATOM" continues, or null for a new one. */
    private fun followUp(): String? {
        val last = lastConversation ?: return null
        val running = OverlayRuntime.host()?.runs?.value?.any { it.conversationId == last && it.phase.active } == true
        return HeyMachine.followUp(last, lastActiveAt, SystemClock.elapsedRealtime(), running)
    }

    /** The "New chat" chip: this request starts a new conversation; the next "Hey ATOM" continues that one instead. */
    fun newChat() {
        lastConversation = null
        turns = emptyList()
        apply(HeyEvent.NewChat)
    }

    /**
     * One look at the app in front, before the overlay draws (the windows wait for it, at most [CAPTURE_WAIT_MS]).
     * Skipped when "Use what's on screen" is off or ATOM itself is in front.
     */
    private fun captureScreen() {
        captureJob?.cancel()
        screen = null
        screenUse = true
        holding = false
        if (!Speech.config.value.wakeScreenContext || OverlayRuntime.appInFront) return
        holding = true
        // An earlier result still on screen must not be in the capture: it goes first, and the compositor gets a
        // frame to drop it.
        val hadWindows = glow != null || panel != null
        if (hadWindows) removeWindows()
        val at = System.currentTimeMillis()
        val app = OverlayRuntime.app
        captureJob = OverlayRuntime.scope.launch {
            if (hadWindows) delay(SETTLE_MS)
            val capture = withTimeoutOrNull(CAPTURE_WAIT_MS) { runCatching { Overlay.hooks.captureScreen() }.getOrNull() }
            if (!isActive) return@launch
            holding = false
            sync()
            val sees = runCatching { Overlay.hooks.seesImages(RunSource.Voice) }.getOrDefault(false)
            val result = withContext(Dispatchers.Default) {
                HeyContext.build(capture, enabled = true, seesImages = sees, ownPackage = app.packageName, capturedAt = at, note = { name ->
                    if (name != null) app.getString(R.string.hey_atom_screen_note_app, name) else app.getString(R.string.hey_atom_screen_note)
                })
            }
            if (stage is HeyStage.Listening || stage is HeyStage.Heard) screen = (result as? HeyScreenResult.Used)?.screen
            captureJob = null
        }
    }

    /** The chip: use (or not) what was on screen for this request. */
    internal fun toggleScreen() {
        if (screen != null) screenUse = !screenUse
    }

    override fun onLevel(level: Float) {
        if (stage is HeyStage.Listening && motion) this.level = level.coerceIn(0f, 1f)
    }

    override fun onPartial(text: String) {
        val before = (stage as? HeyStage.Listening)?.words
        apply(HeyEvent.Partial(text))
        // New words send a wave through the light too (for recognizers that report no loudness).
        if ((stage as? HeyStage.Listening)?.words?.let { it != before } == true) wordsTick++
    }

    override fun onCommand(text: String): Boolean {
        if (stage !is HeyStage.Listening) return false
        if (holding) { // spoken before the screen was read: go without it
            captureJob?.cancel()
            captureJob = null
            holding = false
            sync()
        }
        // The windows could not be added: the user saw nothing, so the command opens ATOM as before. (Over screens
        // that hide other apps' overlays, such as Settings, the window exists but is not drawn; Android does not tell
        // the app, so that case cannot be told apart here.)
        if (panel == null) {
            reset()
            return false
        }
        apply(HeyEvent.Final(text))
        val heard = stage as? HeyStage.Heard ?: return false
        // With ATOM itself in front, the chat shows the run; the overlay only confirms and fades.
        val id = if (OverlayRuntime.appInFront) null else startRun(heard.words, heard.continueIn)
        if (id == null) {
            apply(HeyEvent.NotStarted)
            return false
        }
        onStarted(id)
        return true
    }

    private fun onStarted(id: String) {
        apply(HeyEvent.Started(id))
        // Words for a job that is using the screen right now steer it: the panel steps aside at once, as it did when
        // the job first took the screen, so it never covers what the job reads and taps.
        if (RunOverlays.drives(id)) apply(HeyEvent.ScreenTaken(id))
        // The run may have moved on (or ended) before its first update reaches the overlay.
        OverlayRuntime.host()?.runs?.value?.firstOrNull { it.conversationId == id }?.let { apply(HeyEvent.Progress(it)) }
    }

    override fun onMissed() = apply(HeyEvent.NoSpeech)

    override fun onStopped() = apply(HeyEvent.CaptureStopped)

    private fun startRun(text: String, continueIn: String? = null): String? {
        val host = OverlayRuntime.host() ?: return null
        RunHub.start()
        val context = screen?.takeIf { screenUse }
        // The run holds the context from here on; the overlay lets go of it.
        screen = null
        sentScreen = context?.let { "app=${it.app} chars=${it.text.length} image=${it.imageJpeg != null}" } ?: "none"
        val turn = context?.let { TurnContext(it.text, it.imageJpeg, it.note) }
        if (continueIn != null) {
            // A follow-up continues that conversation (with what is on screen now, if read); while it still runs, the
            // words steer it instead.
            val started = runCatching {
                if (turn != null) host.start(text, continueIn, RunSource.Voice, turn) else host.start(text, continueIn, RunSource.Voice)
            }.getOrNull()
            if (started != null) return started
            return runCatching { host.steer(continueIn, text) }.map { continueIn }.getOrNull()
        }
        return runCatching {
            if (turn != null) host.start(text, RunSource.Voice, turn) else host.start(text, null, RunSource.Voice)
        }.getOrNull()
    }

    // ------------------------------------------------------------------ Runs (from RunHub / RunOverlays)

    internal fun onRuns(runs: List<HostRun>) {
        val s = stage as? HeyStage.Working ?: return
        if (sample) return
        runs.firstOrNull { it.conversationId == s.conversationId }?.let { apply(HeyEvent.Progress(it)) }
    }

    /** True when this overlay presents [run]'s result (so the run capsule shows no result card of its own). */
    internal fun onFinished(run: HostRun): Boolean {
        val s = stage as? HeyStage.Working ?: return false
        if (sample || s.conversationId != run.conversationId) return false
        apply(HeyEvent.Finished(run))
        val answer = run.text.trim()
        if (AutoSpeak.should(
                enabled = OverlayRuntime.prefs.autoSpeak.value,
                shown = stage is HeyStage.Done,
                done = run.phase == RunPhase.Done,
                spokenQuestion = true,
                answer = answer,
                canSpeak = Overlay.readAloud.available,
            )
        ) {
            reading = true
            Overlay.readAloud.speak(Markdown.plain(answer))
        }
        return run.phase != RunPhase.Cancelled
    }

    /** True while the light shows for [conversationId]'s run, the same light the run glow draws. */
    internal fun glowLitFor(conversationId: String): Boolean {
        val s = stage as? HeyStage.Working ?: return false
        return glow != null && !leaving && s.conversationId == conversationId &&
            HeyMachine.glow(s, workingGlow = OverlayRuntime.prefs.edgeGlow.value) != HeyGlow.None
    }

    /** A run starts using the screen: nothing of the overlay may cover what the agent reads and taps. */
    internal fun hideForAgent(conversationId: String): Boolean {
        if (stage == HeyStage.Hidden || panel == null) return false
        apply(HeyEvent.ScreenTaken(conversationId))
        return true
    }

    /** Debug builds' test hook: the next "Hey ATOM" starts a new conversation, as after a long pause. */
    fun forgetConversation() {
        lastConversation = null
    }

    // ------------------------------------------------------------------ Panel actions

    /** The X: stops listening, or stops the run while it works, and closes. */
    fun cancel() = apply(HeyEvent.Cancel)

    /**
     * Back, a swipe down, a tap outside the card or the screen turning off: closes the panel. A working run goes on
     * (the run capsule and the notification carry it).
     */
    fun close() = apply(HeyEvent.Close)

    internal fun tapPanel() = apply(HeyEvent.Open)

    // ------------------------------------------------------------------ Chat bar

    /** The chat bar's field: listening stops at once (the microphone is released) and the keyboard opens. */
    fun startTyping() {
        apply(HeyEvent.StartTyping)
        (stage as? HeyStage.Typing)?.let { draft = it.draft }
    }

    /**
     * The chat bar's Send: the typed words go the same way as spoken ones (the screen context read at the wake word,
     * the same approvals, the same hand-over to the run capsule), or continue the conversation of the result.
     */
    fun send(text: String = draft): Boolean {
        val typed = text.trim()
        if (typed.isEmpty() || stage !is HeyStage.Typing) return false
        apply(HeyEvent.Send(typed))
        val heard = stage as? HeyStage.Heard ?: return false
        draft = ""
        if (sample) return true
        val id = startRun(heard.words, heard.continueIn)
        if (id == null) {
            apply(HeyEvent.NotStarted)
            openApp(heard.continueIn)
            return false
        }
        onStarted(id)
        return true
    }

    /** The chat bar's mic: back to speaking (the "Hey ATOM" capture starts again, without the wake word). */
    fun listenAgain(): Boolean {
        val s = stage
        if (s !is HeyStage.Typing && s !is HeyStage.Done && s != HeyStage.Missed) return false
        if (!sample && !Wake.listenAgain()) return false
        stopReading()
        apply(HeyEvent.Listen)
        draft = ""
        return true
    }

    internal fun answer(approved: Boolean) {
        val pending = (stage as? HeyStage.Working)?.pending ?: return
        if (!sample) OverlayRuntime.host()?.answer(pending.id, approved)
    }

    // ------------------------------------------------------------------ Debug hook

    /** The stage's name ("hidden", "listening", "working", ...), for the debug builds' test hook. */
    val stageName: String
        get() = when (val s = stage) {
            HeyStage.Hidden -> "hidden"
            is HeyStage.Listening -> if (s.words.isEmpty()) "listening" else "partial"
            is HeyStage.Heard -> "heard"
            is HeyStage.Working -> if (s.handedOff) "handed_off" else "working"
            is HeyStage.Typing -> "typing"
            is HeyStage.Opening -> "opening"
            is HeyStage.Done -> "done"
            HeyStage.Missed -> "missed"
        }

    /** The words, run and result of the stage plus which windows exist, for the debug builds' test hook. */
    fun describe(): Map<String, Any?> {
        val s = stage
        return mapOf(
            "stage" to stageName,
            "words" to when (s) {
                is HeyStage.Listening -> s.words
                is HeyStage.Heard -> s.words
                is HeyStage.Typing -> s.draft
                is HeyStage.Working -> s.words
                is HeyStage.Opening -> s.words
                is HeyStage.Done -> s.words
                else -> null
            },
            "conversationId" to when (s) {
                is HeyStage.Working -> s.conversationId
                is HeyStage.Done -> s.conversationId
                else -> null
            },
            "result" to (s as? HeyStage.Done)?.result,
            "draft" to draft,
            "continueIn" to when (s) {
                is HeyStage.Typing -> s.continueIn
                is HeyStage.Listening -> s.continueIn
                is HeyStage.Heard -> s.continueIn
                else -> null
            },
            "screenApp" to screen?.app,
            "screenChars" to (screen?.text?.length ?: 0),
            "screenImage" to (screen?.imageJpeg != null),
            "screenUse" to screenUse,
            "sentScreen" to sentScreen,
            "glowWindow" to (glow != null),
            "panelWindow" to (panel != null),
            "panelMode" to panelMode.name,
            "motion" to motion,
        )
    }

    /**
     * For the debug builds' screenshot hook only: shows [name] with sample content, without a microphone, a run or a
     * timer: listening, partial, partial_screen_off, heard, working, approval, done, failed, missed, opening;
     * run_glow (the run overlay's own glow, without a run); tap_pointer (that glow with the pointer on a sample element:
     * [words] its bounds "left,top,right,bottom", [detail] its caption); hide. [words] is what the user said; [detail] the
     * working step or the result; [app] the app on the screen chip. False when the overlay cannot show.
     */
    fun showSample(name: String, words: String? = null, detail: String? = null, level: Float = 0.55f, app: String? = null): Boolean {
        if (!OverlayRuntime.ready) return false
        RunOverlays.showSampleGlow(false)
        RunOverlays.showSamplePointer(false)
        if (name == "hide") {
            cancel()
            return true
        }
        if (name == "run_glow") { // the light while ATOM operates the phone, the same one this overlay draws
            cancel()
            RunOverlays.showSampleGlow(true)
            return true
        }
        if (name == "tap_pointer") { // the run glow with the pointer on an element about to be tapped; detail: caption
            cancel()
            RunOverlays.showSampleGlow(true)
            RunOverlays.showSamplePointer(true, detail, box = words)
            return true
        }
        if (!Windows.canDrawOverlays()) return false
        sample = true
        timer?.cancel()
        motion = animationsOn()
        val said = words ?: "Set a timer for ten minutes and tell me when the pasta is done"
        val next = when (name) {
            "listening" -> HeyStage.Listening()
            "partial", "partial_screen_off" -> HeyStage.Listening(said)
            "heard" -> HeyStage.Heard(said)
            "working" -> HeyStage.Working(said, SAMPLE_ID, CapsuleStatus.Working, detail ?: "Setting a 10 minute timer in Clock")
            "approval" -> HeyStage.Working(
                said,
                SAMPLE_ID,
                CapsuleStatus.NeedsApproval,
                pending = HostApproval(1, detail ?: "Send a text message to Sam: “Running ten minutes late”", Long.MAX_VALUE),
            )
            "done" -> HeyStage.Done(said, SAMPLE_ID, ok = true, result = HeyMachine.shorten(detail ?: "Your 10 minute timer is running. I’ll ring when the pasta is done."))
            "failed" -> HeyStage.Done(said, SAMPLE_ID, ok = false, result = HeyMachine.shorten(detail ?: "Clock didn’t open. Try again in a moment."))
            "listening_voice" -> HeyStage.Listening(said)
            // The answer and a follow-up, with the conversation's turns in the card.
            "multiturn" -> HeyStage.Done(
                "And one for 5 minutes for the sauce",
                SAMPLE_ID,
                ok = true,
                result = "Done: a second timer for 5 minutes is running too.",
            )
            "missed" -> HeyStage.Missed
            "opening" -> HeyStage.Opening(said)
            // A misheard command opened in the keyboard to fix it.
            "typing" -> HeyStage.Typing(detail ?: "Set a timer for ten minutes and tell me when the past")
            // A follow-up typed under the result.
            "followup" -> HeyStage.Typing(
                detail ?: "And one for 5 minutes for the sauce",
                SAMPLE_ID,
                previous = HeyMachine.shorten("Your 10 minute timer is running. I’ll ring when the pasta is done."),
            )
            else -> return false
        }
        stage = next
        draft = (next as? HeyStage.Typing)?.draft.orEmpty()
        turns = if (name == "multiturn") SAMPLE_TURNS else emptyList()
        sampleVoice?.cancel()
        sampleVoice = if (name == "listening_voice") OverlayRuntime.scope.launch { speakSample() } else null
        captureJob?.cancel()
        holding = false
        // The chip as it shows over the Settings app; no screen is read for a sample.
        screen = if (next is HeyStage.Listening || next is HeyStage.Heard || name == "typing") HeyScreen(app ?: "Settings", "", null, "") else null
        screenUse = name != "partial_screen_off"
        this.level = if (next is HeyStage.Listening && motion) level.coerceIn(0f, 1f) else 0f
        sync()
        return panel != null
    }

    private const val SAMPLE_ID = "debug-hey-atom-sample"
    private var sampleVoice: Job? = null

    private val SAMPLE_TURNS = listOf(
        OverlayMessage(fromUser = true, text = "Set a timer for ten minutes and tell me when the pasta is done"),
        OverlayMessage(fromUser = false, text = "Your 10 minute timer is running. I’ll ring when the pasta is done."),
        OverlayMessage(fromUser = true, text = "And one for 5 minutes for the sauce"),
        OverlayMessage(fromUser = false, text = "Done: a second timer for 5 minutes is running too."),
    )

    /** Debug sample only: a voice that rises and falls like speech, for the frames that show the light moving. */
    private suspend fun speakSample() {
        var t = 0
        while (sample && stage is HeyStage.Listening) {
            val syllable = (t % 7) / 6f
            level = if (t % 7 < 3) 0.35f + 0.6f * (1f - syllable) else 0.08f
            if (t % 21 == 0) wordsTick++
            t++
            delay(90)
        }
    }

    // ------------------------------------------------------------------ Machine

    private fun apply(event: HeyEvent) {
        val before = stage
        val step = HeyMachine.reduce(stage, event)
        stage = step.stage
        val now = stage
        if (now is HeyStage.Heard && now.continueIn == null && before !is HeyStage.Heard) turns = emptyList()
        if (now is HeyStage.Done && before !is HeyStage.Done && !sample) loadTurns(now)
        if (!sample) (conversationOf(now) ?: conversationOf(before))?.let { id ->
            lastConversation = id
            lastActiveAt = SystemClock.elapsedRealtime()
        }
        step.effects.forEach(::perform)
        sync()
    }

    private fun perform(effect: HeyEffect) {
        when (effect) {
            HeyEffect.StopCapture -> if (!sample) Wake.cancelCapture()
            is HeyEffect.StopRun -> if (!sample) OverlayRuntime.host()?.stop(effect.conversationId)
            is HeyEffect.OpenConversation -> openApp(effect.conversationId.takeUnless { sample })
            is HeyEffect.Timer -> {
                timer?.cancel()
                if (!sample) {
                    timer = OverlayRuntime.scope.launch {
                        delay(effect.ms)
                        timer = null
                        apply(HeyEvent.TimerElapsed)
                    }
                }
            }
            HeyEffect.ClearTimer -> {
                timer?.cancel()
                timer = null
            }
        }
    }

    private fun conversationOf(s: HeyStage): String? = when (s) {
        is HeyStage.Working -> s.conversationId
        is HeyStage.Done -> s.conversationId
        else -> null
    }

    /** The conversation's last turns for the card (one query when the answer arrives; the answer itself until then). */
    private fun loadTurns(done: HeyStage.Done) {
        turns = listOf(OverlayMessage(fromUser = true, text = done.words), OverlayMessage(fromUser = false, text = done.result))
        loadTranscript(done.conversationId)
    }

    /** Fills [turns] from [id]'s stored conversation, while the stage still shows that conversation. */
    private fun loadTranscript(id: String) {
        OverlayRuntime.scope.launch {
            val stored = runCatching { Overlay.hooks.transcript(id) }.getOrNull()
            val current = when (val s = stage) {
                is HeyStage.Done -> s.conversationId
                is HeyStage.Listening -> s.continueIn
                is HeyStage.Typing -> s.continueIn
                else -> null
            }
            if (current == id && !stored.isNullOrEmpty()) turns = stored.takeLast(MAX_TURNS).map { m ->
                if (m.fromUser) m else m.copy(text = Markdown.plain(m.text))
            }
        }
    }

    private fun openApp(conversationId: String?) {
        val ctx = panel?.view?.context ?: OverlayRuntime.app
        runCatching { ctx.startActivity(Overlay.hooks.appIntent(ctx, conversationId).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
    }

    // ------------------------------------------------------------------ Windows

    /**
     * Makes the windows match [stage]. Two windows: the light (never touchable) and the card, a window of its own so
     * its frosted glass blurs only what is behind the card.
     */
    private fun sync() {
        val s = stage
        if (s == HeyStage.Hidden) {
            leave()
            return
        }
        if (holding && panel == null) return
        exit?.cancel()
        exit = null
        val wasLeaving = leaving
        leaving = false
        val mode = HeyMachine.panel(s, screenBusy = RunOverlays.view != null)
        if (mode == HeyPanel.None) {
            // Handed to the run capsule: the panel goes at once, so the agent's first look at the screen sees only the
            // app. The light stays a few frames, until the run glow (the same light) has drawn, so the edge never
            // blinks.
            shown = s
            removePanel()
            val light = glow ?: return
            glow = null
            OverlayRuntime.scope.launch {
                delay(HANDOVER_MS)
                light.remove()
            }
            return
        }
        shown = s
        ensureGlow()
        ensurePanel()
        if (mode != panelMode || wasLeaving) applyMode(mode)
        watchScreen(true)
    }

    private fun leave() {
        stopReading()
        timer?.cancel()
        timer = null
        level = 0f
        draft = ""
        turns = emptyList()
        captureJob?.cancel()
        captureJob = null
        holding = false
        screen = null
        if (glow == null && panel == null) {
            reset()
            return
        }
        if (!motion) {
            removeWindows()
            return
        }
        if (leaving) return
        leaving = true
        // Touches go to the app below while the overlay fades.
        panel?.setTouchable(false)
        exit = OverlayRuntime.scope.launch {
            delay(EXIT_MS)
            exit = null
            removeWindows()
        }
    }

    private fun reset() {
        stopReading()
        timer?.cancel()
        timer = null
        captureJob?.cancel()
        captureJob = null
        holding = false
        screen = null
        removeWindows()
        stage = HeyStage.Hidden
    }

    private fun stopReading() {
        if (!reading) return
        reading = false
        runCatching { Overlay.readAloud.stop() }
    }

    private fun ensureGlow() {
        if (glow != null) return
        val slot = Windows.appOverlay() ?: return
        val params = OverlayWindow.params(slot.type, LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT, OverlayWindow.PASS_THROUGH).apply {
            alpha = OverlayWindow.MAX_PASS_THROUGH_ALPHA
            title = GLOW_TITLE
        }
        val w = OverlayWindow(slot.context, params) { HeyEdgeLight() }
        // Decoration only: screen readers and the agent's screen reading skip it.
        w.view.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        if (w.show()) glow = w
    }

    private fun ensurePanel() {
        if (panel != null) return
        val slot = Windows.appOverlay() ?: return
        val ctx = slot.context
        val w = CardWindow(ctx, PANEL_TITLE, onBack = { close() }, onOutsideTouch = { close() }) { HeyCardWindow() }
        placePanel(w, ctx)
        w.onBlurChanged = { enabled ->
            blurred = enabled
            applyGlass()
        }
        w.onKeyboard = { px -> keyboardHeight = px.toFloat() }
        panelMode = HeyPanel.None
        if (!w.show()) return
        panel = w
        blurred = w.blurEnabled() && !Windows.powerSave()
        applyGlass()
        // Rotation, a new resolution or a theme change: the card is sized and placed again for the new screen.
        removeConfigListener = Windows.onConfigurationChanged {
            val card = panel ?: return@onConfigurationChanged
            val now = Windows.appOverlay()?.context ?: return@onConfigurationChanged
            placePanel(card, now)
            if (cardHeight > 0) card.setHeight(cardHeight)
            applyGlass()
        }
    }

    /** The card's width, bottom gap, height cap and theme for the screen as it is now. */
    private fun placePanel(w: CardWindow, ctx: Context) {
        val area = Windows.area(ctx)
        bottomInset = area.bottom
        dark = (ctx.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) != Configuration.UI_MODE_NIGHT_NO
        val d = ctx.resources.displayMetrics.density
        screenHeight = area.height
        w.place(
            widthPx = minOf(area.width - 24 * d, 560 * d).roundToInt(),
            bottomPx = (area.bottom + 10 * d).roundToInt(),
        )
    }

    /** The card's frosted glass: ATOM's glass tint for the theme, over a blur of what is behind when available. */
    private fun applyGlass() {
        val w = panel ?: return
        val d = w.view.resources.displayMetrics.density
        val tint = HeyGlass.tint(dark = dark, blurred = blurred)
        w.setGlass(tint, cornerPx = HeyGlass.CORNER_DP * d, blurPx = if (blurred) (AtomGlass.BlurRadius.value * d).roundToInt() else 0)
    }

    /**
     * Modal: the card has focus (Back closes) and a tap anywhere else closes it. Typing: the same, with the keyboard.
     * Inline: the app keeps focus and every touch; a touch outside the card closes it.
     */
    private fun applyMode(mode: HeyPanel) {
        panelMode = mode
        panel?.setInput(modal = mode == HeyPanel.Modal, typing = mode == HeyPanel.Typing)
        panel?.setTouchable(true)
        watchKeyboard(mode == HeyPanel.Typing)
    }

    /**
     * While typing, also asks the accessibility service where the keyboard's top edge is, a few times as it slides
     * in and then every second (it can change height, or close with Back): some phones never send the card the
     * keyboard's insets, and the card then has to move above it from this alone. Off once typing ends.
     */
    private fun watchKeyboard(on: Boolean) {
        keyboardWatch?.cancel()
        keyboardWatch = null
        if (!on) {
            panel?.setKeyboard(0)
            return
        }
        keyboardWatch = OverlayRuntime.scope.launch {
            var wait = 0L
            for (step in KEYBOARD_PROBE_MS) {
                delay(step - wait)
                wait = step
                probeKeyboard()
            }
            while (true) {
                delay(1_000)
                probeKeyboard()
            }
        }
    }

    private fun probeKeyboard() {
        val card = panel ?: return
        val probe = Windows.keyboardProbe() ?: return // the service cannot see the windows: the insets decide alone
        val top = probe.top ?: return card.setKeyboard(0)
        val screen = Windows.appOverlay()?.context?.let { Windows.area(it).height } ?: return
        card.setKeyboard((screen - top).roundToInt().coerceAtLeast(0))
    }

    /** The card follows its content's height. */
    internal fun onCardHeight(px: Int) {
        if (px <= 0) return
        cardHeight = px
        panel?.setHeight(px)
    }

    private fun removePanel() {
        keyboardWatch?.cancel()
        keyboardWatch = null
        keyboardHeight = 0f
        removeConfigListener?.invoke()
        removeConfigListener = null
        cardHeight = 0
        panel?.remove()
        panel = null
        panelMode = HeyPanel.None
    }

    private fun removeWindows() {
        exit?.cancel()
        exit = null
        glow?.remove()
        glow = null
        removePanel()
        watchScreen(false)
        leaving = false
        level = 0f
        if (stage == HeyStage.Hidden) {
            shown = HeyStage.Hidden
            sample = false
        }
    }

    /** The screen turning off closes the panel. Registered only while the overlay shows. */
    private fun watchScreen(on: Boolean) {
        if (on == (screenReceiver != null)) return
        if (on) {
            val receiver = object : BroadcastReceiver() {
                override fun onReceive(context: Context, intent: Intent) {
                    if (intent.action == Intent.ACTION_SCREEN_OFF) close()
                }
            }
            runCatching {
                ContextCompat.registerReceiver(OverlayRuntime.app, receiver, IntentFilter(Intent.ACTION_SCREEN_OFF), ContextCompat.RECEIVER_NOT_EXPORTED)
            }.onSuccess { screenReceiver = receiver }
        } else {
            screenReceiver?.let { runCatching { OverlayRuntime.app.unregisterReceiver(it) } }
            screenReceiver = null
        }
    }

    private fun keyguardLocked(): Boolean =
        OverlayRuntime.app.getSystemService(KeyguardManager::class.java)?.isKeyguardLocked == true

    /** False when "Remove animations" (animator duration scale 0) is on. */
    private fun animationsOn(): Boolean = runCatching { ValueAnimator.areAnimatorsEnabled() }.getOrDefault(true)

    private const val EXIT_MS = 280L
    private const val MAX_TURNS = 8
    private const val CAPTURE_WAIT_MS = 600L
    private const val SETTLE_MS = 120L
    private const val HANDOVER_MS = 80L

    /** When to look for the keyboard after typing starts, in ms (it slides in over about a third of a second). */
    private val KEYBOARD_PROBE_MS = longArrayOf(150, 400, 700)
    const val GLOW_TITLE = "AtomHeyAtomGlow"
    const val PANEL_TITLE = "AtomHeyAtom"
}
