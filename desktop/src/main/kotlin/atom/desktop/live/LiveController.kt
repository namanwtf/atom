package atom.desktop.live

import atom.core.agent.Taint
import atom.core.llm.LlmEngine
import atom.desktop.DesktopAi
import atom.desktop.RobotScreen
import atom.desktop.Screen
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** What a Live session uses on this computer; tests pass fakes. */
class LiveEnv(
    val screen: () -> Screen?,
    val reader: () -> ScreenReader,
    val engine: (DesktopAi) -> LlmEngine,
    val systemVoice: SystemVoice?,
    val problems: (wantMic: Boolean) -> List<LiveProblem>,
    /** Whether Live may open the microphone (false in tests). */
    val voice: Boolean = true,
    val openSettings: (SettingsPane) -> Unit = {},
    val settleMs: Long = LiveAgent.SETTLE_MS,
    /** How long a highlight waits for a click before the model hears nothing happened. */
    val guideQuietMs: Long = GuideSteps.QUIET_S * 1000L,
    /** Watch the screen for changes while a highlight is up (off in tests: their screen never changes). */
    val watchScreen: Boolean = true,
) {
    companion object {
        private val robot: Screen? by lazy { RobotScreen.orNull() }

        fun real() = LiveEnv(
            screen = { robot },
            reader = { ScreenReader.forThisComputer() },
            engine = { it.engine() },
            systemVoice = SystemVoice(),
            problems = { LivePermissions.check(wantMic = it) },
            openSettings = { LivePermissions.open(it) },
        )
    }
}

/**
 * One ATOM Live session on the computer: the pill's state, the voice, and the act loop, with every way to interrupt
 * it. Something new said or typed replaces the request under way ([TurnRunner]); Stop, Esc or "stop" ends the step at
 * once; "just do it" turns guiding into doing; "bye" or the shortcut ends the session; it ends on its own after
 * [MAX_MS]. Nothing of the screen or the sound is kept: the pictures and the audio live in memory until they are sent.
 */
class LiveController(
    private val scope: CoroutineScope,
    private val ai: () -> DesktopAi?,
    private val env: LiveEnv = LiveEnv.real(),
) {
    private val _ui = MutableStateFlow(LiveUi(shortcut = Shortcut.label()))
    val ui: StateFlow<LiveUi> = _ui.asStateFlow()

    private val runner = TurnRunner(scope)
    private var sessionJob: Job? = null
    private var voiceJob: Job? = null
    private var speakJob: Job? = null

    @Volatile
    private var realtime: RealtimeVoice? = null

    /** Everything the user said or typed this session: the only words that count as theirs. */
    @Volatile
    private var words: String = ""
    private val earlier = ArrayDeque<String>()
    private var taint = Taint()

    @Volatile
    private var lastRequest: String? = null

    @Volatile
    private var question: CompletableDeferred<Boolean>? = null

    @Volatile
    private var guideWait: CompletableDeferred<GuideEvent>? = null

    @Volatile
    private var reader: ScreenReader = ScreenReader.None
    private var sight: Sight? = null
    private var hands: Hands? = null

    /** ATOM's own marks on screen by window (the pill, the frame, a highlight), painted over in what the model sees. */
    @Volatile
    private var ownRects: Map<String, List<IntArray>> = emptyMap()

    @Synchronized
    fun setOwn(window: String, rects: List<IntArray>) {
        ownRects = if (rects.isEmpty()) ownRects - window else ownRects + (window to rects)
    }

    private fun own(): List<IntArray> = ownRects.values.flatten()

    val running: Boolean get() = _ui.value.on

    /** The shortcut: starts Live, or ends it when it is on. */
    fun toggle() = if (running) end() else start()

    /**
     * Starts a session with [request] as the first thing to do, or hands [request] to the running one. [mode] null:
     * from the words ("show me how…" guides), else doing.
     */
    fun start(mode: LiveMode? = null, request: String? = null) {
        if (running) {
            request?.let { submit(it, mode) }
            return
        }
        val screen = env.screen()
        val problems = runCatching { env.problems(env.voice) }.getOrDefault(emptyList())
        reader = runCatching { env.reader() }.getOrDefault(ScreenReader.None)
        val plan = if (env.voice) VoicePlan.choose(ai()) else VoicePlan.Plan(VoiceKind.TypeOnly("Type what you want ATOM to do."))
        val micOk = LivePermissions.micOk(problems)
        val kind = if (!micOk && plan.kind !is VoiceKind.TypeOnly) VoiceKind.TypeOnly("ATOM can't use the microphone. You can type.") else plan.kind
        taint = Taint().apply { readOutside("the screen (Live)") }
        words = ""
        lastRequest = null
        synchronized(earlier) { earlier.clear() }
        sight = screen?.let { Sight(it, { reader }, ::own) }
        hands = screen?.let { Hands(it, selfInput = { GlobalKeys.selfInput() }) }
        _ui.value = LiveUi(
            on = true, mode = mode ?: request?.let(LiveWords::modeFor) ?: LiveMode.Do, voice = kind, endsAt = System.currentTimeMillis() + MAX_MS, problems = problems,
            shortcut = Shortcut.label(), said = if (screen == null) NO_SCREEN else "",
        )
        GlobalKeys.watching = true
        sessionJob = scope.launch {
            delay(MAX_MS - WARN_MS)
            tell(ONE_MINUTE)
            delay(WARN_MS)
            end(TIME_UP)
        }
        if (micOk && env.voice) startVoice(plan)
        request?.let { submit(it, mode) }
    }

    /** Ends the session; [reason] shows until the next one. */
    fun end(reason: String = ENDED) {
        if (!running) return
        runner.cancel()
        listOf(voiceJob, sessionJob, speakJob).forEach { it?.cancel() }
        env.systemVoice?.stop()
        realtime?.hush()
        realtime = null
        question?.complete(false)
        guideWait?.complete(GuideEvent.Done)
        GlobalKeys.watching = false
        ownRects = emptyMap()
        _ui.value = LiveUi(ended = reason, shortcut = _ui.value.shortcut, voice = _ui.value.voice)
    }

    /**
     * Something the user said or typed. Stop, "just do it" and goodbye are handled here; anything else becomes the
     * request, cancelling the one under way. [fromVoiceModel]: the real-time voice passed it on in its own words (the
     * user's own words were already heard), so it does not count as the user's words.
     */
    fun submit(text: String, mode: LiveMode? = null, fromVoiceModel: Boolean = false) {
        val t = text.trim()
        if (t.isEmpty() || !running) return
        hush()
        when (LiveWords.intent(t)) {
            LiveIntent.Stop -> {
                if (!fromVoiceModel) _ui.update { it.copy(heard = t) }
                stopStep()
                return
            }
            LiveIntent.End -> {
                end()
                return
            }
            LiveIntent.JustDoIt -> {
                if (!fromVoiceModel) addWords(t)
                _ui.update { it.copy(mode = LiveMode.Do, heard = if (fromVoiceModel) it.heard else t) }
                val last = lastRequest
                if (last != null) go(last, LiveMode.Do) else _ui.update { it.copy(said = "Tell me what to do.") }
                return
            }
            LiveIntent.Request -> Unit
        }
        if (!fromVoiceModel) addWords(t)
        val m = mode ?: if (LiveWords.modeFor(t) == LiveMode.Guide) LiveMode.Guide else _ui.value.mode
        _ui.update { it.copy(heard = if (fromVoiceModel) it.heard else t, mode = m) }
        go(t, m)
    }

    private fun addWords(t: String) {
        words = (words + "\n" + t).takeLast(MAX_WORDS)
    }

    private fun go(request: String, mode: LiveMode) {
        lastRequest = request
        val ai = ai()
        if (ai == null) {
            _ui.update { it.copy(said = "Choose an AI first, with the AI button in ATOM's window.") }
            return
        }
        val sight = sight
        val hands = hands
        if (sight == null || hands == null) {
            _ui.update { it.copy(said = NO_SCREEN) }
            return
        }
        question?.complete(false)
        runner.start { n -> turn(n, request, mode, ai, sight, hands) }
    }

    private suspend fun turn(n: Int, request: String, mode: LiveMode, ai: DesktopAi, sight: Sight, hands: Hands) {
        _ui.update { it.copy(phase = LivePhase.Thinking, said = "", doing = null, guide = null) }
        sight.reset()
        val answer = try {
            val agent = LiveAgent(
                env.engine(ai), ai.model.ifBlank { atom.llm.cloud.Providers.byId(ai.provider)?.defaultModel.orEmpty() },
                sight, hands, { reader }, ::own, agentHost(n), settleMs = env.settleMs,
            )
            val earlierNow = synchronized(earlier) { earlier.toList() }
            agent.run(LiveAgent.Turn(request, mode, words, earlierNow), taint)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            "That did not work: ${e.message?.take(160) ?: e::class.simpleName}"
        }
        if (!runner.current(n)) return
        synchronized(earlier) {
            earlier.addLast("“${request.take(120)}” → ${answer.take(160)}")
            while (earlier.size > MAX_EARLIER) earlier.removeFirst()
        }
        _ui.update { it.copy(phase = LivePhase.Ready, said = answer, doing = null, controlling = false, guide = null) }
        tell(answer)
    }

    private fun agentHost(n: Int) = object : LiveAgent.Host {
        override fun doing(caption: String?) {
            if (runner.current(n)) _ui.update { it.copy(doing = caption, phase = if (caption != null) LivePhase.Acting else LivePhase.Thinking) }
        }

        override fun said(text: String) {
            if (runner.current(n)) _ui.update { it.copy(said = text) }
        }

        override fun controlling(on: Boolean) {
            _ui.update { it.copy(controlling = on && running) }
        }

        override suspend fun ask(question: LiveQuestion): Boolean {
            val d = CompletableDeferred<Boolean>()
            this@LiveController.question = d
            _ui.update { it.copy(question = question, phase = LivePhase.Asking, doing = null) }
            tell("I need your OK: ${question.action}. Click Allow or Don't on ATOM's bar.")
            return try {
                withTimeoutOrNull(QUESTION_MS) { d.await() } ?: false
            } finally {
                this@LiveController.question = null
                _ui.update { it.copy(question = null, phase = LivePhase.Thinking) }
            }
        }

        override suspend fun guide(mark: GuideMark, frame: Frame): GuideEvent {
            val d = CompletableDeferred<GuideEvent>()
            guideWait = d
            _ui.update { it.copy(guide = mark, phase = LivePhase.Guiding, said = mark.caption, doing = null) }
            tell(mark.caption)
            return try {
                coroutineScope {
                    val watch = launch {
                        delay(OVERLAY_UP_MS)
                        val base = if (env.watchScreen) withContext(Dispatchers.IO) { runCatching { sight?.signatureNow() }.getOrNull() } else null
                        var waited = OVERLAY_UP_MS
                        while (isActive) {
                            delay(WATCH_MS)
                            waited += WATCH_MS
                            if (base != null && withContext(Dispatchers.IO) { runCatching { sight?.movedFrom(base) == true }.getOrDefault(false) }) {
                                d.complete(GuideEvent.ScreenChanged)
                                break
                            }
                            if (waited >= env.guideQuietMs) {
                                d.complete(GuideEvent.Quiet((waited / 1000).toInt()))
                                break
                            }
                        }
                    }
                    try {
                        d.await()
                    } finally {
                        watch.cancel()
                    }
                }
            } finally {
                guideWait = null
                _ui.update { it.copy(guide = null, phase = LivePhase.Thinking) }
                setOwn(GUIDE_WINDOW, emptyList())
                delay(AFTER_GUIDE_MS) // the highlight is gone before the next picture
            }
        }
    }

    /** Stop, Esc or "stop": ends the step under way at once; the session stays on. */
    fun stopStep() {
        hush()
        val was = runner.cancel()
        question?.complete(false)
        guideWait?.complete(GuideEvent.Done)
        _ui.update {
            it.copy(
                phase = LivePhase.Ready, doing = null, guide = null, question = null, controlling = false,
                said = if (was) "Stopped. What next?" else it.said,
            )
        }
    }

    /** The user's answer to the question on the pill: only a click on Allow says yes. */
    fun answer(yes: Boolean) {
        question?.complete(yes)
    }

    /** "Done" on the pill while a highlight is up. */
    fun guideDone() {
        guideWait?.complete(GuideEvent.Done)
    }

    /** A click anywhere on screen (the global listener); a click on ATOM's own bar is not the user's step. */
    fun userClicked(x: Int, y: Int) {
        val wait = guideWait ?: return
        if (ownRects[PILL_WINDOW].orEmpty().any { r -> x >= r[0] && x < r[0] + r[2] && y >= r[1] && y < r[1] + r[3] }) return
        wait.complete(GuideEvent.Click(x, y))
    }

    /** The pill's "Do it" / "Show me": switching while ATOM works starts the same request over the new way. */
    fun setMode(mode: LiveMode) {
        if (!running || _ui.value.mode == mode) return
        _ui.update { it.copy(mode = mode) }
        val last = lastRequest
        if (last != null && runner.busy) go(last, mode)
    }

    fun toggleMute() {
        _ui.update { it.copy(muted = !it.muted, listening = it.muted && it.voice !is VoiceKind.TypeOnly) }
        if (_ui.value.muted) hush()
    }

    fun openSettings(pane: SettingsPane) = env.openSettings(pane)

    /** Started by the linked phone ("On my computer, show me how to…"); the user sees it on the computer. */
    fun fromPhone(request: String, mode: LiveMode, phone: String): String {
        scope.launch { start(mode, request) }
        val what = if (mode == LiveMode.Guide) "showing the user how, step by step, with highlights on the computer's screen" else "doing it on the computer while the user watches"
        return "ATOM Live started on this computer from $phone: it is $what. The user answers any question there, on the computer. " +
            "Tell the user to look at the computer; they can talk or type to ATOM there, or press ${Shortcut.label()} to end it."
    }

    /** Stops ATOM's voice now (the user spoke, typed or pressed Stop). */
    private fun hush() {
        speakJob?.cancel()
        env.systemVoice?.stop()
        realtime?.hush()
    }

    /** Says [text]: through the real-time voice when there is one, else the computer's own voice. Nothing when muted. */
    private fun tell(text: String) {
        if (_ui.value.muted || text.isBlank()) return
        realtime?.let {
            it.note("tell the user, in a few words: $text")
            return
        }
        val v = env.systemVoice ?: return
        if (_ui.value.voice is VoiceKind.TypeOnly || !v.available) return
        speakJob?.cancel()
        speakJob = scope.launch { v.say(text) }
    }

    private fun startVoice(plan: VoicePlan.Plan) {
        when (val k = plan.kind) {
            is VoiceKind.Realtime -> {
                val proto = RealtimeVoice.protocolFor(k.provider)
                val key = plan.realtime
                if (proto == null || key == null) {
                    plan.dictation?.let { startDictation(it) }
                    return
                }
                val rv = RealtimeVoice(proto, key.key, realtimeHost())
                realtime = rv
                _ui.update { it.copy(listening = !it.muted) }
                voiceJob = scope.launch {
                    try {
                        rv.run()
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        if (realtime === rv) realtime = null
                        if (!running) return@launch
                        val d = plan.dictation
                        if (d != null) {
                            _ui.update { it.copy(said = "The live voice stopped, so ATOM listens another way now.") }
                            startDictation(d)
                        } else {
                            _ui.update { it.copy(voice = VoiceKind.TypeOnly("The live voice stopped: ${e.message?.take(80)}. You can type."), listening = false) }
                        }
                    }
                }
            }
            is VoiceKind.Dictation -> plan.dictation?.let { startDictation(it) }
            is VoiceKind.TypeOnly -> Unit
        }
    }

    private fun startDictation(key: VoiceKey) {
        val stt = Dictation(key)
        _ui.update { it.copy(voice = VoiceKind.Dictation(key.provider), listening = !it.muted) }
        voiceJob = scope.launch(Dispatchers.IO) {
            try {
                Mic(RATE).use { mic ->
                    val cut = Utterances(RATE)
                    var shown = false
                    while (isActive) {
                        val pcm = mic.read(CHUNK_MS)
                        if (pcm.isEmpty()) break
                        // ATOM's own voice is not the user's: no listening while it speaks, or while muted.
                        if (_ui.value.muted || env.systemVoice?.speaking == true) {
                            cut.reset()
                        } else {
                            cut.feed(pcm)?.let { utterance -> launch { stt.words(utterance, RATE)?.let { submit(it) } } }
                        }
                        if (cut.hearing != shown) {
                            shown = cut.hearing
                            _ui.update { u -> if (shown && (u.phase == LivePhase.Ready)) u.copy(phase = LivePhase.Hearing) else if (!shown && u.phase == LivePhase.Hearing) u.copy(phase = LivePhase.Ready) else u }
                        }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _ui.update { it.copy(voice = VoiceKind.TypeOnly("The microphone stopped. You can type."), listening = false) }
            }
        }
    }

    private fun realtimeHost() = object : RealtimeVoice.Host {
        private var fresh = true

        override val muted: Boolean get() = _ui.value.muted

        override fun heard(text: String) {
            addWords(text)
            val start = fresh
            fresh = false
            _ui.update { it.copy(heard = ((if (start) "" else it.heard) + text).takeLast(SHOWN)) }
        }

        override fun said(text: String) {
            fresh = true
            _ui.update { it.copy(said = (it.said + text).takeLast(SHOWN)) }
        }

        override fun speaking(on: Boolean) {
            if (on) fresh = true
            _ui.update { u ->
                when {
                    on && u.phase == LivePhase.Ready -> u.copy(phase = LivePhase.Speaking, said = "")
                    !on && u.phase == LivePhase.Speaking -> u.copy(phase = LivePhase.Ready)
                    else -> u
                }
            }
        }

        override fun hearing(on: Boolean) {
            _ui.update { u ->
                when {
                    on && u.phase == LivePhase.Ready -> u.copy(phase = LivePhase.Hearing)
                    !on && u.phase == LivePhase.Hearing -> u.copy(phase = LivePhase.Ready)
                    else -> u
                }
            }
        }

        override fun request(text: String, mode: LiveMode) = submit(text, mode, fromVoiceModel = true)
        override fun stopStep() = this@LiveController.stopStep()
        override fun end() {
            scope.launch {
                delay(END_GRACE_MS)
                this@LiveController.end()
            }
        }
    }

    companion object {
        /** A session lasts at most ten minutes, as on the phone. */
        const val MAX_MS = 10 * 60 * 1000L
        const val WARN_MS = 60_000L
        const val QUESTION_MS = 90_000L
        const val OVERLAY_UP_MS = 900L
        const val WATCH_MS = 700L
        const val AFTER_GUIDE_MS = 180L
        const val END_GRACE_MS = 2_000L
        const val RATE = 16_000
        const val CHUNK_MS = 100
        const val SHOWN = 280
        const val MAX_WORDS = 8_000
        const val MAX_EARLIER = 6

        const val PILL_WINDOW = "pill"
        const val BORDER_WINDOW = "border"
        const val GUIDE_WINDOW = "guide"

        const val ENDED = "Live ended."
        const val TIME_UP = "Live ends after 10 minutes. Start it again any time."
        const val ONE_MINUTE = "One minute left in this Live session."
        const val NO_SCREEN = "ATOM can't use this computer's screen here."
    }
}
