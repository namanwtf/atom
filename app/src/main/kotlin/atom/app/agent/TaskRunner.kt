package atom.app.agent

import atom.device.switches.ToolSwitches
import android.app.Application
import atom.app.AppGraph
import atom.app.data.Attachment
import atom.app.data.AttachmentKind
import atom.app.data.Attachments
import atom.app.data.Conversation
import atom.app.data.EngineSelection
import atom.app.data.EntryKind
import atom.app.data.StoredMessage
import atom.app.data.TitleSource
import atom.app.engine.RouteException
import atom.app.engine.RoutedEngine
import atom.app.feature.Features
import atom.app.service.AgentService
import atom.core.agent.Agent
import atom.core.agent.AgentEvent
import atom.core.agent.Compactor
import atom.core.agent.ContextPacker
import atom.core.agent.HistorySearch
import atom.core.agent.MessageInfo
import atom.core.agent.RunControl
import atom.core.agent.Scrubber
import atom.core.agent.StopReason
import atom.core.agent.TinyModel
import atom.core.agent.TitleGenerator
import atom.core.llm.ChatMessage
import atom.core.llm.ContentPart
import atom.core.llm.LlmErrors
import atom.core.llm.LlmException
import atom.core.llm.ReasoningSupport
import atom.core.llm.ReasoningEffort
import atom.core.llm.Role
import atom.core.llm.ToolSpec
import atom.core.runtime.PhoneLease
import atom.core.runtime.QueuedMessage
import atom.core.runtime.SteerQueue
import atom.core.tool.Risk
import atom.core.tool.Tool
import atom.core.tool.ToolContext
import atom.core.tool.ToolExposure
import atom.core.tool.ToolRegistry
import atom.core.tool.ToolResult
import atom.core.tool.schema
import atom.device.Accessibility
import atom.device.DeviceTools
import atom.automation.CapabilityTools
import atom.automation.ToolGroups
import atom.automation.ToolOrigin
import atom.linux.LinuxTools
import atom.ui.feature.AgentHost
import atom.ui.feature.HostApproval
import atom.ui.feature.HostRun
import atom.ui.feature.HostStep
import atom.ui.feature.RunPhase
import atom.ui.feature.RunSource
import atom.ui.feature.StepState
import atom.ui.permission.PermissionAsks
import atom.web.WebFeature
import atom.app.data.ModelRole
import atom.characters.session.CharacterRun
import atom.characters.session.CharacterSession
import atom.extend.subagent.SubagentRuns
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject

/**
 * An approval the run waits for. [reason] is one line on why it asks; [taskGrantable] offers "allow all commands for
 * this task" (shell-type calls in a run the user started).
 */
data class PendingApproval(
    val id: Long,
    val action: String,
    val expiresAtMillis: Long,
    val reason: String? = null,
    val taskGrantable: Boolean = false,
    /** When nobody answers by [expiresAtMillis] the run pauses (true) or the action is declined (false). */
    val pausesOnTimeout: Boolean = false,
    /** Nobody answered in time and the run paused; the question stays open until the user answers. */
    val parked: Boolean = false,
)

enum class RunOutcome { Completed, StepLimit, OutputLimit, Failed, Cancelled }

data class RetryNotice(val attempt: Int, val of: Int, val untilMillis: Long, val reason: String)

/** Everything the UI and the notifications need about one conversation's run (active or just finished). */
data class LiveRun(
    val runId: String,
    /** The record so far: history, the new user turn and every committed step (sensitive results scrubbed). */
    val conversation: Conversation,
    val source: RunSource,
    val phase: RunPhase,
    /** Stored index where this run's turn begins. */
    val turnStart: Int,
    val startedAt: Long,
    val stream: StreamState = StreamState(),
    val engineLabel: String? = null,
    val onDevice: Boolean = false,
    val notice: String? = null,
    val retry: RetryNotice? = null,
    val pending: PendingApproval? = null,
    val currentTool: String? = null,
    /** A tool the provider runs on its side right now ("Running Web search"). */
    val hostedTool: atom.core.llm.HostedToolKind? = null,
    val compacting: Boolean = false,
    val outcome: RunOutcome? = null,
    val error: String? = null,
    val finalText: String? = null,
    val inputTokens: Int = 0,
    val outputTokens: Int = 0,
    /** "<name> is replying…" in character chats. */
    val replyingLabel: String? = null,
    /** This run produces an alternative character reply (no tools) instead of a new turn. */
    val regenerating: Boolean = false,
    /** For a finished run that acted on the phone: whether its result was checked (Verified, Not verified, Failed). */
    val verdict: atom.core.agent.TaskVerdict? = null,
    /** For a finished run: a message sent while it worked is left over and runs next (see [AgentHost]'s HostRun). */
    val followUp: Boolean = false,
) {
    val active: Boolean get() = phase.active
}

sealed interface CompactResult {
    data class Done(val summarized: Int, val tokensBefore: Int, val tokensAfter: Int) : CompactResult
    data object NothingToCompact : CompactResult
    data object Busy : CompactResult
    data class Failed(val message: String) : CompactResult
}

/**
 * Runs agent tasks for any number of conversations in parallel. Each run streams into its own [LiveRun], keeps a
 * small checkpoint per step, waits for phone control only when it actually calls a phone-UI tool, and can be
 * steered, paused, resumed or stopped at safe points. Every source (chat, bubble, voice, schedules) goes through it.
 */
class TaskRunner(private val app: Application, private val graph: AppGraph) : AgentHost {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val lock = Any()
    private val executions = HashMap<String, Execution>()
    private val byRunId = ConcurrentHashMap<String, Execution>()
    private val queues = ConcurrentHashMap<String, SteerQueue>()
    private val approvals = ConcurrentHashMap<Long, CompletableDeferred<Boolean>>()
    private val approvalSeq = AtomicLong()
    private var holdCount = 0

    /** Exclusive phone-UI control shared by every run (and visible to overlays). */
    val lease = PhoneLease()

    private val _live = MutableStateFlow<Map<String, LiveRun>>(emptyMap())

    /** Active runs plus the last finished run per conversation, by conversation id. */
    val liveRuns: StateFlow<Map<String, LiveRun>> = _live.asStateFlow()

    /** The run that most needs attention (pending approval first, then the newest active run). */
    val live: StateFlow<LiveRun?> = _live
        .map { runs -> runs.values.firstOrNull { it.pending != null } ?: runs.values.filter { it.active }.maxByOrNull { it.startedAt } }
        .stateIn(scope, SharingStarted.Eagerly, null)

    override val runs: StateFlow<List<HostRun>> = _live
        .map { runs -> runs.values.sortedByDescending { it.startedAt }.map(::toHostRun) }
        .stateIn(scope, SharingStarted.Eagerly, emptyList())

    val isRunning: Boolean get() = _live.value.values.any { it.active }

    fun isRunning(conversationId: String): Boolean = _live.value[conversationId]?.active == true

    fun queue(conversationId: String): SteerQueue = queues.getOrPut(conversationId) { SteerQueue() }

    // ------------------------------------------------------------------ Starting

    /** Legacy entry used by voice commands: a new conversation from [prompt]. */
    fun start(base: Conversation?, prompt: String): Boolean {
        val id = send(base, prompt, emptyList(), RunSource.Chat) ?: return false
        graph.postChatRequest(atom.app.ChatRequest.Open(id))
        return true
    }

    override fun start(prompt: String, conversationId: String?, source: RunSource, attachments: List<String>): String? =
        start(prompt, conversationId, source, attachments, capabilities = null)

    /**
     * A new conversation whose first turn also shows the model [context] ("Hey ATOM": what was on screen). The
     * context lives only in this run's request; the conversation stores the prompt and the context's short note.
     */
    override fun start(prompt: String, source: RunSource, context: atom.ui.feature.TurnContext): String? =
        launchTurn(TurnRequest(Conversation.newId(), base = null, prompt = prompt, attachments = emptyList(), source = source, context = context))

    /** A follow-up in [conversationId] whose turn also shows the model [context]; null while that conversation runs. */
    override fun start(prompt: String, conversationId: String?, source: RunSource, context: atom.ui.feature.TurnContext): String? {
        if (conversationId != null && isRunning(conversationId)) return null
        return launchTurn(TurnRequest(conversationId ?: Conversation.newId(), base = null, prompt = prompt, attachments = emptyList(), source = source, context = context))
    }

    /**
     * Starts a run whose tool set is limited to [capabilities] (scheduled tasks, automation agent steps). Null keeps
     * every tool; an empty set is "Chat only" and the run gets no tools at all.
     */
    fun start(
        prompt: String,
        conversationId: String?,
        source: RunSource,
        attachments: List<String>,
        capabilities: Set<atom.automation.Capability>?,
        context: atom.ui.feature.TurnContext? = null,
    ): String? {
        if (conversationId != null && isRunning(conversationId)) return null
        val id = conversationId ?: Conversation.newId()
        if (attachments.isEmpty()) {
            return launchTurn(TurnRequest(id, base = null, prompt = prompt, attachments = emptyList(), source = source, capabilities = capabilities, context = context))
        }
        if (!claim(id)) return null
        scope.launch {
            // Image files are sent as pixels (downscaled copies); anything else is passed as a path reference.
            val atts = attachments.mapNotNull { Attachments.fromPathForModel(app, it) }
            release(id)
            launchTurn(TurnRequest(id, base = null, prompt = prompt, attachments = atts, source = source, capabilities = capabilities, context = context))
        }
        return id
    }

    /**
     * Sends a user message in [conversation] (a new one when null). While that conversation runs, the message is
     * queued instead ("Queued · N"). Returns the conversation id, or null if there was nothing to send.
     */
    fun send(conversation: Conversation?, text: String, attachments: List<Attachment>, source: RunSource = RunSource.Chat): String? {
        if (text.isBlank() && attachments.isEmpty()) return null
        val id = conversation?.id ?: Conversation.newId()
        val running = synchronized(lock) { executions[id] }
        if (running != null) {
            // Show-me mode waits for the user's tap: a message typed meanwhile ends the step now and is read at once.
            if (attachments.isEmpty() && running.guiding && atom.ui.feature.GuideMarks.waiting) {
                queue(id).add(text.trim(), steer = true)
                atom.ui.feature.GuideMarks.interrupt(text)
                return id
            }
            val images = attachments.count { it.kind == AttachmentKind.Image }
            val queued = queue(id).add(text.trim(), attachments.map { it.path }, hasImages = images > 0, imageCount = images)
            queuedAttachments["$id#${queued.id}"] = attachments
            return id
        }
        return launchTurn(TurnRequest(id, conversation, text.trim(), attachments, source))
    }

    /** Runs [conversation] as it is; its last visible message must be the user's (regenerate, edit). */
    fun resend(conversation: Conversation, source: RunSource = RunSource.Chat): String? {
        if (isRunning(conversation.id)) return null
        return launchTurn(TurnRequest(conversation.id, conversation, prompt = null, attachments = emptyList(), source = source))
    }

    /** The feature notes each recent conversation's system prompt was built with, for its follow-ups. */
    private val stableHints = atom.core.agent.StableHints()

    private val queuedAttachments = ConcurrentHashMap<String, List<Attachment>>()

    /** Conversations reserved by [start] while their attachments are prepared, so a second start is refused. */
    private val claimed = HashSet<String>()

    private fun claim(id: String): Boolean = synchronized(lock) { if (executions.containsKey(id) || id in claimed) false else claimed.add(id) }

    private fun release(id: String) = synchronized(lock) { claimed.remove(id) }

    /**
     * Character chats: produces another reply for the character message at stored [answerIndex] (no tools, one
     * model call). The reply is kept as a switchable candidate; later turns stay as they are.
     */
    fun regenerateCharacterReply(conversation: Conversation, answerIndex: Int): String? {
        if (isRunning(conversation.id)) return null
        val answer = conversation.messages.getOrNull(answerIndex) ?: return null
        if (answer.message.role != Role.Assistant || answer.message.toolCalls.isNotEmpty()) return null
        val base = conversation.copy(messages = conversation.messages.take(answerIndex))
        return launchTurn(
            TurnRequest(conversation.id, base, prompt = null, attachments = emptyList(), source = RunSource.Chat, regenerate = Regenerate(conversation, answerIndex)),
        )
    }

    /** Switches the character message at [answerIndex] to candidate [index] and saves it. */
    suspend fun selectCandidate(conversationId: String, answerIndex: Int, index: Int): Boolean {
        if (isRunning(conversationId)) return false
        val c = graph.conversations.load(conversationId) ?: return false
        val m = c.messages.getOrNull(answerIndex) ?: return false
        val set = runCatching { CharacterSession.selectCandidate(conversationId, m.createdAt.toString(), index) }.getOrNull() ?: return false
        graph.conversations.update(conversationId) { conv ->
            conv.copy(messages = conv.messages.mapIndexed { i, s -> if (i == answerIndex) s.copy(message = ChatMessage.assistant(set.current)) else s })
        }
        return true
    }

    /** Character chats: changes a stored message's text in place, keeping every later turn. */
    suspend fun editInPlace(conversationId: String, index: Int, text: String): Boolean {
        if (isRunning(conversationId)) return false
        val clean = text.trim()
        if (clean.isEmpty()) return false
        var key: String? = null
        var assistant = false
        val saved = graph.conversations.update(conversationId) { conv ->
            val m = conv.messages.getOrNull(index) ?: return@update conv
            key = m.createdAt.toString()
            assistant = m.message.role == Role.Assistant
            val msg = if (assistant) ChatMessage.assistant(clean) else ChatMessage.user(clean)
            conv.copy(messages = conv.messages.mapIndexed { i, s -> if (i == index) s.copy(message = msg, edited = true) else s }, updatedAt = System.currentTimeMillis())
        } ?: return false
        if (assistant) key?.let { runCatching { CharacterSession.replaceCandidate(saved.id, it, clean) } }
        return true
    }

    private fun takeQueuedAttachments(conversationId: String, m: QueuedMessage): List<Attachment> =
        queuedAttachments.remove("$conversationId#${m.id}") ?: m.attachments.mapNotNull { Attachments.fromPath(it) }

    /** The full conversation and the character reply being regenerated. */
    private class Regenerate(val original: Conversation, val answerIndex: Int)

    private class TurnRequest(
        val conversationId: String,
        val base: Conversation?,
        val prompt: String?,
        val attachments: List<Attachment>,
        val source: RunSource,
        val regenerate: Regenerate? = null,
        /** Tool families this run may use; null = all tools, empty = none. */
        val capabilities: Set<atom.automation.Capability>? = null,
        /** Shown to the model with this turn only, never stored (see [start] with a TurnContext). */
        val context: atom.ui.feature.TurnContext? = null,
    )

    private fun launchTurn(request: TurnRequest): String? {
        val now = System.currentTimeMillis()
        val execution = synchronized(lock) {
            if (executions[request.conversationId] != null || request.conversationId in claimed) return null
            Execution(UUID.randomUUID().toString(), request).also {
                executions[request.conversationId] = it
                byRunId[it.runId] = it
            }
        }
        val placeholder = (request.base ?: Conversation.empty(request.conversationId, now)).let { base ->
            if (request.prompt == null) base else base.copy(messages = base.messages + turnEntries(request, now))
        }
        _live.update {
            it + (request.conversationId to LiveRun(
                runId = execution.runId,
                conversation = placeholder,
                source = request.source,
                phase = RunPhase.Starting,
                turnStart = (request.base?.messages?.size ?: 0).coerceAtMost(placeholder.messages.size),
                startedAt = now,
                regenerating = request.regenerate != null,
            ))
        }
        execution.job = scope.launch(execution.dispatcher) { execution.run() }
        AgentService.start(app)
        askForNotificationsIfLong(request.conversationId)
        return request.conversationId
    }

    /**
     * Notifications are not asked at first launch. The first time a task is still running after a few seconds
     * (so it will likely continue while the user is elsewhere), Atom asks once, with the reason; quick answers never
     * trigger it.
     */
    private fun askForNotificationsIfLong(conversationId: String) {
        scope.launch {
            delay(NOTIFY_ASK_AFTER_MS)
            if (isRunning(conversationId)) {
                PermissionAsks.notifications(app, "ATOM shows a running task in a notification, so you can follow it or stop it after you leave the app.")
            }
        }
    }

    /** The user's message, plus a notice when the turn carries context the conversation does not keep. */
    private fun turnEntries(request: TurnRequest, now: Long): List<StoredMessage> =
        listOfNotNull(userEntry(request, now), request.context?.takeIf { it.note.isNotBlank() }?.let { StoredMessage.notice(it.note, now) })

    private fun userEntry(request: TurnRequest, now: Long) =
        StoredMessage(ChatMessage.user(request.prompt.orEmpty()), attachments = request.attachments, createdAt = now)

    // ------------------------------------------------------------------ Control

    override fun steer(conversationId: String, text: String) {
        if (text.isBlank()) return
        if (!isRunning(conversationId)) {
            start(text, conversationId, RunSource.Chat)
            return
        }
        queue(conversationId).add(text.trim(), steer = true)
        // A show-me step waiting for the user's tap ends at once, so the run reads this now.
        if (synchronized(lock) { executions[conversationId] }?.guiding == true) atom.ui.feature.GuideMarks.interrupt(text)
    }

    /** "Send now" for a queued message; starts a turn right away when nothing runs. */
    fun sendNow(conversationId: String, queuedId: Long) {
        val q = queue(conversationId)
        if (isRunning(conversationId)) {
            q.sendNow(queuedId)
            return
        }
        val message = q.items.value.firstOrNull { it.id == queuedId } ?: return
        q.remove(queuedId)
        scope.launch {
            val base = graph.conversations.load(conversationId)
            send(base, message.text, takeQueuedAttachments(conversationId, message))
        }
    }

    override fun clearQueued(conversationId: String) {
        queues[conversationId]?.items?.value?.map { it.id }?.forEach { removeQueued(conversationId, it) }
    }

    fun removeQueued(conversationId: String, queuedId: Long) {
        queuedAttachments.remove("$conversationId#$queuedId")?.let(Attachments::deleteImages)
        queue(conversationId).remove(queuedId)
    }

    override fun pause(conversationId: String) {
        val e = synchronized(lock) { executions[conversationId] } ?: return
        if (e.paused.value) return
        e.paused.value = true
        lease.pause(e.runId)
        updateRun(conversationId) { copy(phase = RunPhase.Paused) }
        refreshHolds()
    }

    override fun resume(conversationId: String) {
        val e = synchronized(lock) { executions[conversationId] } ?: return
        if (!e.paused.value) return
        e.paused.value = false
        lease.resume(e.runId)
        updateRun(conversationId) { copy(phase = if (pending != null) RunPhase.WaitingForApproval else RunPhase.Running) }
        refreshHolds()
    }

    /** Cancels the run; whatever finished so far is kept. */
    override fun stop(conversationId: String) {
        val e = synchronized(lock) { executions[conversationId] }
        if (e?.guiding == true) atom.ui.feature.GuideMarks.interrupt()
        e?.job?.cancel()
    }

    fun stopAll() {
        synchronized(lock) { executions.values.toList() }.forEach { it.job?.cancel() }
    }

    /** Stops the run and waits until its results are saved. Returns false if saving failed. */
    suspend fun stopAndSave(conversationId: String): Boolean {
        val e = synchronized(lock) { executions[conversationId] } ?: return true
        e.job?.cancel()
        e.job?.join()
        return e.saved
    }

    override fun answer(approvalId: Long, approved: Boolean) {
        approvals[approvalId]?.complete(approved)
    }

    /** Approves [approvalId] and lets its run's shell commands run without asking until that run ends. */
    override fun allowForTask(approvalId: Long) {
        synchronized(lock) { executions.values.firstOrNull { it.owns(approvalId) } }?.grantShell()
        approvals[approvalId]?.complete(true)
    }

    /**
     * Changes a conversation's own settings (title, pin, model, reasoning). A running task keeps the change, so its
     * final save cannot undo it. Returns the saved conversation, or null if it was never saved yet.
     */
    suspend fun editConversation(conversationId: String, change: (Conversation) -> Conversation): Conversation? {
        val e = synchronized(lock) { executions[conversationId] }
        e?.applyMeta(change)
        val saved = graph.conversations.update(conversationId, change)
        // A finished run's snapshot stays on show (chat header, drawer); give it the same title, pin and settings.
        if (saved != null && !isRunning(conversationId)) {
            updateRun(conversationId) {
                if (active) this else copy(conversation = conversation.withMetaOf(saved))
            }
        }
        return saved
    }

    /** Drops the finished state of [conversationId] (its conversation is saved). */
    fun clearFinished(conversationId: String) {
        _live.update { runs -> runs[conversationId]?.takeIf { !it.active }?.let { runs - conversationId } ?: runs }
    }

    /**
     * "Enable auto read-aloud" (chat More menu, Speech settings): reads each finished chat answer with the
     * configured spoken-answer service. Tagged with the answer's turn so its Read aloud button shows Stop.
     */
    private fun autoReadAloud(conversation: Conversation, answer: String?, answerIndex: Int?) {
        val text = answer?.takeIf { it.isNotBlank() } ?: return
        val speech = atom.voice.speech.Speech.config.value
        if (!speech.autoReadAloud || !speech.ttsConfigured) return
        // The turn that holds the spoken answer: a regenerated character reply can sit before later turns.
        val turnKey = runCatching {
            val turns = Transcript.of(conversation.messages).filterIsInstance<ChatItem.Turn>()
            (answerIndex?.let { i -> turns.lastOrNull { it.answerIndex == i } } ?: turns.lastOrNull())?.key
        }.getOrNull()
        // ReadAloud is driven from the main thread (its UI Stop button too); runs finish on a worker thread.
        android.os.Handler(android.os.Looper.getMainLooper()).post {
            runCatching { atom.voice.tts.ReadAloud.speak(text, atom.voice.tts.ReadAloudSource.Chat, turnKey) }
        }
    }

    /** Finished runs stay visible for the host's "last result", but only a few are kept in memory. */
    private fun pruneFinished() {
        _live.update { runs ->
            val finished = runs.values.filter { !it.active }.sortedByDescending { it.startedAt }
            if (finished.size <= KEEP_FINISHED) runs else runs - finished.drop(KEEP_FINISHED).map { it.conversation.id }.toSet()
        }
    }

    // ------------------------------------------------------------------ Steps that worked (LearnedSteps)

    /** Requests a person made; scheduled and automation runs neither teach nor use learned steps. */
    private fun learnsFrom(source: RunSource): Boolean = source != RunSource.Automation && source != RunSource.Schedule

    private fun learnedFile(): java.io.File = LearnedSteps.file(app)

    /** The app [request] starts by opening, as a step ATOM takes itself, when its name is exactly an installed app's. */
    private fun openingFor(request: TurnRequest, plain: Boolean, taken: Set<String>): atom.core.agent.Replay? {
        if (!plain || request.regenerate != null || !learnsFrom(request.source) || !Accessibility.connected.value) return null
        val name = atom.core.agent.OpenFirst.appName(request.prompt.orEmpty()) ?: return null
        val labels = runCatching { atom.device.apps.AppResolver.launchableLabels(app) }.getOrNull() ?: return null
        val label = atom.core.agent.OpenFirst.match(name, labels) ?: return null
        return atom.core.agent.Replay.opening(label, taken, atom.core.agent.OpenFirst.rest(request.prompt.orEmpty()))
    }

    /**
     * The one web address [request] gives, as a step ATOM takes itself: opened in the agent browser when the request
     * is about it ([routedGroups] has the browser, whose tools are loaded), otherwise read with read_page. A small
     * model given a link otherwise often searches the web for it and reads some other page.
     */
    private fun pageFor(request: TurnRequest, plain: Boolean, taken: Set<String>, routedGroups: List<String>, registry: ToolRegistry): atom.core.agent.Replay? {
        if (!plain || request.regenerate != null || !learnsFrom(request.source)) return null
        val browsing = "browser" in routedGroups && registry["browser_open"] != null
        val url = atom.core.agent.OpenFirst.url(request.prompt.orEmpty(), browsing) ?: return null
        val tool = if (browsing) "browser_open" else "read_page".takeIf { registry[it] != null } ?: return null
        return atom.core.agent.Replay.page(tool, url, taken)
    }

    /** Keeps the steps of a finished run ([run]: its stored entries) for requests like [prompt]. */
    private fun learn(prompt: String, run: List<StoredMessage>) {
        val results = run.filter { it.kind == EntryKind.Message && it.message.role == Role.Tool }.associateBy { it.message.toolCallId }
        val calls = run.filter { it.kind == EntryKind.Message && it.message.role == Role.Assistant }
            .flatMap { it.message.toolCalls }
            .map { c -> results[c.id].let { r -> LearnedSteps.Call(c.name, c.argumentsJson, r?.message?.text, r?.isError ?: true) } }
        val routine = LearnedSteps.learn(prompt, calls, System.currentTimeMillis()) ?: return
        runCatching {
            synchronized(LearnedSteps.lock) {
                val file = learnedFile()
                LearnedSteps.save(file, LearnedSteps.add(LearnedSteps.load(file), routine))
            }
        }
    }

    // ------------------------------------------------------------------ For subagents

    /** The tools of run [runId] (a [ToolContext.taskId]), without the run's own lease and history tools. */
    fun toolsOf(runId: String): List<Tool> = byRunId[runId]?.tools.orEmpty().filter { it.spec.name !in RUN_SCOPED }

    /** Run [runId]'s pause and phone-lease control, for agents it spawns. Steering stays with the parent. */
    fun controlOf(runId: String): RunControl {
        val e = byRunId[runId] ?: return RunControl.None
        return object : RunControl {
            override suspend fun checkpoint() = e.control.checkpoint()
            override suspend fun acquirePhone() = e.control.acquirePhone()
        }
    }

    /** The conversation run [runId] (a [ToolContext.taskId]) belongs to, e.g. for WebHost.conversationOf. */
    fun conversationOf(runId: String): String? = byRunId[runId]?.conversationId

    /** Where run [runId] came from (chat, bubble, a schedule...); null for a run that is not found. */
    fun sourceOf(runId: String): RunSource? = byRunId[runId]?.source

    /** The model run [runId] actually uses. */
    fun selectionOf(runId: String): EngineSelection? = byRunId[runId]?.selectionInUse

    /**
     * Whether run [runId] may use provider-hosted search, for its subagents. False for a run without the web and
     * for a run that is not found (nothing to inherit from).
     */
    fun hostedSearchOf(runId: String): Boolean = byRunId[runId]?.hostedSearchInUse ?: false

    /** Context window of the newest active run, for features that size themselves to it. */
    fun currentContextWindow(): Int? = byRunId.values.maxByOrNull { it.startedAt }?.windowInUse

    // ------------------------------------------------------------------ Manual compaction

    suspend fun compact(conversationId: String): CompactResult {
        if (isRunning(conversationId)) return CompactResult.Busy
        val conversation = graph.conversations.load(conversationId) ?: return CompactResult.NothingToCompact
        val view = ModelHistory.build(conversation.messages)
        var routed: RoutedEngine? = null
        return try {
            // A summary needs no web: no provider-hosted search on this call.
            val engine = graph.router.acquire(selectionFor(conversation).first, hostedSearch = false).also { routed = it }
            val known = engine.contextWindow ?: runCatching { graph.modelInfo.contextWindow(engine.selection ?: selectionFor(conversation).first) }.getOrNull()
            val limits = engine.modelLimits(graph.settings.current().limits, known)
            val config = engine.agentConfig("", emptyList(), slowApprovals = false, limits = limits).copy(contextWindow = known)
            val window = config.usableWindow ?: config.packing.budgetTokens ?: atom.core.agent.ContextPolicy.UNKNOWN_WINDOW_BUDGET
            val cut = Compactor.cutIndex(view.messages, keepRecentTokens = (window * 0.3).toInt())
            if (cut <= 0) return CompactResult.NothingToCompact
            val before = ContextPacker.measure("", view.messages, config.context)
            val result = Compactor.summarize(
                engine.engine,
                Compactor.request(
                    engine.model,
                    view.messages.subList(0, cut),
                    maxOutputTokens = limits.compactionSummaryTokens(window),
                    transcriptBudgetChars = limits.compactionTranscriptChars(window),
                    // Thinking off or brief: the summary needs room, not deep thought.
                    reasoning = engine.briefReasoning(),
                    toolResultChars = limits.compactionToolResultChars,
                    argumentChars = limits.compactionArgumentChars,
                ),
            )
            val summary = Compactor.summaryMessage(result.summary)
            val at = view.storedIndex.getOrElse(cut) { conversation.messages.size }
            val after = ContextPacker.measure("", listOf(summary) + view.messages.drop(cut), config.context)
            graph.conversations.update(conversationId) { c ->
                val messages = c.messages.toMutableList().apply { add(at.coerceAtMost(size), StoredMessage.summary(summary)) }
                c.copy(messages = messages, stats = c.stats.withCompaction(result.stats, before, after), contextTokens = after, updatedAt = System.currentTimeMillis())
            }
            CompactResult.Done(cut, before, after)
        } catch (e: CancellationException) {
            throw e
        } catch (e: RouteException) {
            CompactResult.Failed(e.message ?: "")
        } catch (e: LlmException) {
            CompactResult.Failed(LlmErrors.explain(e))
        } finally {
            withContext(NonCancellable) { routed?.let { graph.router.release(it) } }
        }
    }

    // ------------------------------------------------------------------ Recovery

    /** Folds checkpoints of runs that a crash or kill cut short back in, and marks them interrupted. Never replays. */
    suspend fun recover() {
        for (id in graph.journal.pending()) {
            if (isRunning(id)) continue
            val saved = graph.conversations.load(id)
            if (saved == null) {
                // A chat that cannot be read right now keeps its journal for the next start.
                if (!graph.conversations.isUnreadable(id)) graph.journal.finish(id)
                continue
            }
            val replay = runCatching { graph.journal.replay(id, saved) }
            if (replay.isFailure) continue
            val replayed = replay.getOrNull() ?: saved
            val closed = replayed.messages + ModelHistory.closeOpenCalls(replayed.messages, INTERRUPTED_RESULT)
            val notice = StoredMessage.notice(app.getString(atom.app.R.string.run_interrupted))
            runCatching { graph.conversations.save(replayed.copy(messages = closed + notice, updatedAt = System.currentTimeMillis())) }
                .onSuccess { graph.journal.finish(id) }
        }
    }

    // ------------------------------------------------------------------ Shared helpers

    private fun updateRun(conversationId: String, change: LiveRun.() -> LiveRun) {
        _live.update { runs -> runs[conversationId]?.let { runs + (conversationId to it.change()) } ?: runs }
    }

    /** Power, accessibility events, wake lock and keep-screen-on follow the set of active, unpaused runs. */
    private fun refreshHolds() {
        // A paused run (paused by the user, or parked for up to a day after an approval nobody answered) does not keep
        // the screen events coming from every app the user opens: resuming it takes the hold again.
        val hold = synchronized(lock) { executions.values.any { !it.paused.value } }
        synchronized(lock) {
            if (hold && holdCount == 0) {
                graph.power.start()
                Accessibility.setTaskActive(true)
            } else if (!hold && holdCount > 0) {
                Accessibility.setTaskActive(false)
                graph.power.stop()
            }
            holdCount = if (hold) 1 else 0
        }
        scope.launch {
            holdsMutex.withLock {
                // A run waiting for the screen to be unlocked is parked: no wake lock while it waits (the screen-on and
                // user-present broadcasts wake it).
                // Waiting for an approval is parked the same way.
                val now = synchronized(lock) {
                    executions.values.count { !it.paused.value && !it.awaitingApproval && !atom.ui.feature.ScreenWait.waiting(it.runId) }
                }
                graph.runPower.update(now, graph.settings.current().keepScreenOn)
            }
        }
    }

    private val holdsMutex = Mutex()

    init {
        // The Advanced limits for the places that read them outside a run's start (subagent budget, new tasks).
        scope.launch { graph.settings.settings.map { it.limits }.distinctUntilChanged().collect { AdvancedLimits.apply(it) } }
        // "Keep screen on while running" applies at once, also to a run already going.
        scope.launch { graph.settings.settings.map { it.keepScreenOn }.distinctUntilChanged().collect { refreshHolds() } }
        // A run starting or ending a wait for the screen to be unlocked changes what holds the wake lock.
        scope.launch { atom.ui.feature.ScreenWait.tasks.collect { refreshHolds() } }
    }

    /** The conversation's own model if it still exists, else the default; second is a notice when it fell back. */
    private suspend fun selectionFor(conversation: Conversation): Pair<EngineSelection?, String?> {
        val default = graph.settings.current().selection
        val saved = conversation.selection ?: return default to null
        if (available(saved)) return saved to null
        val notice = app.getString(atom.app.R.string.run_model_gone, describe(saved), default?.let(::describe) ?: app.getString(atom.app.R.string.engine_none))
        return default to notice
    }

    /**
     * The light or strong model for [prompt] when Smart mode is on and both are set; else null. [earlier] holds the
     * conversation's earlier user requests, newest first, so a bare "continue" or "yes" stays on the task's tier. A
     * pick that cannot run right now (removed, or on-device while the pack is missing or local runs are paused with
     * no cloud fallback) gives way to the other one rather than failing the task.
     */
    private suspend fun smartSelection(settings: atom.app.data.AppSettings, prompt: String, earlier: List<String>): EngineSelection? {
        val smart = settings.smart
        if (!smart.ready) return null
        // No tool groups are known before the run starts: the prompt is the signal.
        val tier = TaskClassifier.decideFollowUp(prompt, earlier).tier
        val (first, second) = if (tier == Tier.LIGHT) smart.light to smart.strong else smart.strong to smart.light
        return listOfNotNull(first, second).firstOrNull { available(it) && runnableNow(it, settings) }
    }

    /** False for an on-device model the router would refuse right now; cloud models are always runnable here. */
    private fun runnableNow(selection: EngineSelection, settings: atom.app.data.AppSettings): Boolean = when (selection) {
        is EngineSelection.Cloud -> true
        is EngineSelection.Local -> atom.app.ondevice.OnDevicePack.ready.value &&
            (settings.cloudFallback != null || runCatching { graph.power.localInferenceAllowed }.getOrDefault(true))
    }

    private suspend fun available(selection: EngineSelection): Boolean = runCatching { graph.modelInfo.existsLoaded(selection) }.getOrDefault(true)

    private fun describe(selection: EngineSelection): String = runCatching { graph.modelInfo.label(selection) }.getOrDefault(
        when (selection) {
            is EngineSelection.Cloud -> selection.model
            is EngineSelection.Local -> selection.installedModelId
        },
    )

    /** The model role a run from [source] uses when its conversation has no model of its own; null = primary. */
    private fun roleFor(source: RunSource): ModelRole? = when (source) {
        RunSource.Chat -> null
        RunSource.Bubble, RunSource.Assistant, RunSource.Voice -> ModelRole.Assistant
        RunSource.Automation, RunSource.Schedule -> ModelRole.Scheduled
    }

    private fun toHostRun(run: LiveRun): HostRun {
        val messages = run.conversation.messages
        val steps = ArrayList<HostStep>()
        for (i in run.turnStart until messages.size) {
            val m = messages[i]
            if (m.message.role != Role.Assistant) continue
            for (call in m.message.toolCalls) {
                val result = messages.drop(i + 1).takeWhile { it.message.role == Role.Tool }.firstOrNull { it.message.toolCallId == call.id }
                steps += HostStep(
                    id = "$i:${call.id}",
                    tool = call.name,
                    summary = Transcript.argsLine(call.argumentsJson),
                    state = when {
                        result == null -> if (run.active) StepState.Running else StepState.Unknown
                        result.isError -> StepState.Failed
                        else -> StepState.Completed
                    },
                    durationMs = result?.durationMs,
                )
            }
        }
        val lastAnswer = messages.lastOrNull { it.message.role == Role.Assistant && it.message.toolCalls.isEmpty() && it.kind == EntryKind.Message }
        return HostRun(
            conversationId = run.conversation.id,
            title = run.conversation.title,
            source = run.source,
            phase = run.phase,
            text = run.stream.text.ifEmpty { if (!run.active) lastAnswer?.message?.text.orEmpty() else "" },
            steps = steps,
            pending = run.pending?.let { HostApproval(it.id, it.action, it.expiresAtMillis, it.reason) },
            queued = queues[run.conversation.id]?.items?.value?.map { it.text }.orEmpty(),
            error = run.error,
            verdict = run.verdict,
            followUp = run.followUp,
        )
    }

    // ------------------------------------------------------------------ One run

    private inner class Execution(val runId: String, private val request: TurnRequest) {
        val dispatcher = Dispatchers.IO.limitedParallelism(1)
        var job: Job? = null
        val paused = MutableStateFlow(false)

        @Volatile
        var saved = true

        private val id = request.conversationId
        val conversationId: String get() = id
        val source: RunSource get() = request.source
        private lateinit var conversation: Conversation
        private val stored = ArrayList<StoredMessage>()
        private val view = ArrayList<Int>()
        private val pendingSteer = ArrayDeque<QueuedMessage>()

        /** Show-me mode for this run ([atom.core.guide.GuideRun]): on while the user is shown how, off after "just do it". */
        private val guide = atom.core.guide.GuideRun(on = false)

        /** Whether this run guided the user at any point: such a run teaches no steps. */
        @Volatile
        private var guided = false

        /** True while this run is in show-me mode. */
        val guiding: Boolean get() = guide.on
        private var turnStart = 0
        private var stats = atom.core.agent.SessionStats()
        private var contextTokens: Int? = null
        private var contextWindow: Int? = null
        private var outcome: RunOutcome? = null
        private var error: String? = null
        private var finalText: String? = null

        /** The run ended at the step limit because the loop guard found it repeating itself. */
        private var stuck = false

        /** The task-level check the agent ended with; null for a run that did nothing on the phone. */
        private var verdict: atom.core.agent.TaskVerdict? = null
        private var routed: RoutedEngine? = null
        private var support = ReasoningSupport.None
        private var journalOpen = false

        private val pendingText = StringBuilder()
        private val pendingReasoning = StringBuilder()
        private var flushJob: Job? = null

        private val myApprovals = ConcurrentHashMap.newKeySet<Long>()

        /** A tool waits for the user's approval; the run holds no wake lock meanwhile. */
        @Volatile
        var awaitingApproval = false
        private var titleCandidate: Conversation? = null

        /** This run's size limits ([ModelLimits]), set once the engine is known. */
        @Volatile
        private var runLimits: atom.core.agent.ModelLimits = atom.core.agent.ModelLimits.Default

        private val toolContext = object : ToolContext {
            override val taskId: String = runId
            override val limits: atom.core.agent.ModelLimits get() = runLimits
            override suspend fun confirm(action: String): Boolean = requestApproval(atom.core.tool.ApprovalRequest(action))
            override suspend fun approve(request: atom.core.tool.ApprovalRequest): Boolean = requestApproval(request)
        }

        /**
         * "Allow all commands for this task": shell, terminal_run, terminal_job_start and terminal_session sends run
         * without asking until this run ends. Never saved, never offered to scheduled or automation runs, and
         * commands that look plainly destructive still ask.
         */
        private val shellGrant = atom.core.tool.TaskGrant(
            offered = request.source != RunSource.Automation && request.source != RunSource.Schedule,
        )

        fun owns(approvalId: Long): Boolean = approvalId in myApprovals

        fun grantShell() = shellGrant.grant()

        val startedAt = System.currentTimeMillis()

        @Volatile
        var tools: List<Tool> = emptyList()

        @Volatile
        var selectionInUse: EngineSelection? = null

        val hostedSearchInUse: Boolean get() = hostedSearchAllowed()

        @Volatile
        var windowInUse: Int? = null

        val control = object : RunControl {
            override suspend fun checkpoint() {
                if (!paused.value) return
                flushStream()
                paused.first { !it }
            }

            override fun drainSteering(): List<ChatMessage> {
                val messages = queue(id).drainSteering()
                pendingSteer.addAll(messages)
                // "Just do it" hands the work back to ATOM; "show me" mid-run turns show-me mode on.
                messages.lastOrNull { it.text.isNotBlank() }?.let { m ->
                    guide.on = atom.core.guide.GuideIntent.guideFor(m.text, spoken, guiding = guide.on)
                    if (guide.on) guided = true
                }
                return messages.map { m ->
                    val atts = takeQueuedAttachments(id, m)
                    pendingAttachments.addLast(atts)
                    val note = Attachments.describeForModel(atts)
                    ChatMessage.user(listOfNotNull(m.text.takeIf { it.isNotBlank() }, note).joinToString("\n\n"))
                }
            }

            override suspend fun acquirePhone() {
                if (lease.holds(runId)) return
                if (lease.state.value.holder != null) updateRun(id) { copy(phase = RunPhase.WaitingForControl) }
                lease.acquire(runId)
                updateRun(id) { if (phase == RunPhase.WaitingForControl) copy(phase = RunPhase.Running) else this }
            }

            // Only a run that holds phone control (it drove the screen) has the screen read for its end check.
            override suspend fun finalState(): String? = if (lease.holds(runId)) atom.device.screen.FinalScreen.describe() else null
        }

        /**
         * Provider-hosted search follows the run's capabilities, the web_search switch on the Tool list and "Web
         * search and reading" in Settings.
         */
        private fun hostedSearchAllowed(): Boolean = CapabilityTools.hostedSearch(
            request.capabilities,
            webSearchToolOn = ToolSwitches.isToolOn("web_search"),
            webEnabled = WebFeature.webEnabled(app),
        )

        private val pendingAttachments = ArrayDeque<List<Attachment>>()

        /**
         * A request the user spoke (voice chat, Live): they wait in real time, so the phone is worked at the quick
         * pace ([atom.ui.feature.PhonePace]) and the run answers without the end-of-task check.
         */
        private val spoken: Boolean get() = request.source == RunSource.Voice && request.regenerate == null

        /** The learned steps this run was given as a hint, if any: a failed run counts against them. */
        private var learnedInUse: LearnedSteps.Routine? = null

        /** Provider-hosted calls running in the current model call. */
        private val hostedCalls = atom.core.agent.HostedCalls()

        /** The text of this turn's request: the new prompt, or the last user message when resuming. */
        private fun smartPrompt(): String =
            request.prompt ?: stored.lastOrNull { it.message.role == Role.User }?.message?.text.orEmpty()

        /** Whether the turn before this one showed the user how (it called guide_step): "ok", "next" then go on showing. */
        private fun guidedBefore(): Boolean {
            val lastUser = stored.indexOfLast { it.message.role == Role.User }
            if (lastUser <= 0) return false
            val before = stored.subList(0, lastUser)
            val prevUser = before.indexOfLast { it.message.role == Role.User }
            return before.drop(prevUser + 1).any { e -> e.message.toolCalls.any { it.name == atom.core.guide.GuideGate.TOOL } }
        }

        /** The user's requests before this turn's, newest first (this turn's own message is already stored). */
        private fun earlierRequests(): List<String> =
            stored.filter { it.message.role == Role.User }.map { it.message.text.orEmpty() }.dropLast(1).asReversed()

        suspend fun run() {
            var character: CharacterRun? = null
            var subagentWatch: Job? = null
            try {
                prepare()
                if (spoken) atom.ui.feature.PhonePace.startQuick(runId)
                refreshHolds()
                val settings = graph.settings.current()
                val (saved, fallbackNotice) = selectionFor(conversation)
                // Runs from the bubble, the assistant, voice or schedules use their role's model unless the
                // conversation has its own.
                // Only a model the user set for the role counts: a role left on "follows primary" lets Smart pick.
                val role = roleFor(request.source)?.takeIf { conversation.selection == null }
                val roleSelection = role?.let { r -> runCatching { graph.modelRoles.get(r).selection }.getOrNull() }?.takeIf { available(it) }
                // Smart model: an opt-in per-task pick between the light and strong models. A model the user chose
                // for this conversation, or for the role, still wins.
                val smartPick = if (roleSelection == null && conversation.selection == null) {
                    smartSelection(settings, smartPrompt(), earlierRequests())
                } else {
                    null
                }
                val selection = roleSelection ?: smartPick ?: saved
                // Capability-limited runs without the web get no provider-hosted search either.
                val hostedSearch = hostedSearchAllowed()
                val engine = graph.router.acquire(selection, hostedSearch = hostedSearch).also { routed = it }
                selectionInUse = engine.selection ?: selection
                val window = engine.contextWindow ?: runCatching { graph.modelInfo.contextWindow(selectionInUse) }.getOrNull()
                windowInUse = window
                val limits = engine.modelLimits(settings.limits, window).also { runLimits = it }
                AdvancedLimits.apply(settings.limits)
                // Tool descriptions and the scheduled-task memo are sized for the model this run uses.
                atom.extend.mcp.McpTools.maxDescription = limits.mcpDescriptionChars
                atom.automation.task.TaskEngine.promptMemoChars = limits.taskMemoChars
                support = ReasoningSupport.of(engine.reasoning.supported, engine.reasoning.levels)
                val conversationEffort = conversation.reasoningEffort ?: settings.defaultReasoning
                val wantedEffort = if (role != null && roleSelection != null) {
                    runCatching { graph.modelRoles.resolveReasoning(role, roleSelection, conversationEffort) }.getOrDefault(conversationEffort)
                } else {
                    conversationEffort
                }
                val reasoningSetting = support.request(
                    enabled = conversation.reasoningEnabled ?: settings.reasoningByDefault,
                    effort = engine.snapReasoning(wantedEffort),
                )

                val images = loadTurnImages(limits.imagesKept)
                val history = ModelHistory.build(stored, images, replaysReasoning = engine.engine.capabilities.replaysReasoning)
                    .let { built -> withTurnContext(built, engine.engine.capabilities.vision) }
                view.clear()
                view.addAll(history.storedIndex)

                // Character chats: the character block is built (and the chat marked active, which enables the
                // story memory tool) before the tools are gathered.
                character = runCatching {
                    CharacterSession.prepareRun(id, history.messages, window, regenerate = request.regenerate != null)
                }.getOrNull()
                character?.let { c -> updateRun(id) { copy(replyingLabel = c.replyingLabel) } }

                // The groups the request most likely needs: phrase rules over the request and the recent tool calls.
                val routedGroups = atom.automation.ToolRouter.route(
                    request = request.prompt ?: history.messages.lastOrNull { it.role == Role.User }?.text.orEmpty(),
                    recentTools = history.messages.takeLast(RECENT_FOR_ROUTING).flatMap { m -> m.toolCalls.map { it.name } },
                )
                // "Show me how": ATOM rings each element on the real screen and the user taps it; every tool that would
                // act refuses in code (GuideGate). A tiny model has no room for it, and a character stays in its story.
                val tinyEngine = engine.onDevice && engine.tinyModel
                val guideOn = character == null && request.regenerate == null && !tinyEngine && learnsFrom(request.source) &&
                    (atom.core.guide.GuideIntent.guideFor(smartPrompt(), spoken, guiding = guidedBefore()) ||
                        smartPrompt().trim() == app.getString(atom.app.R.string.chat_show_me_request))
                guide.on = guideOn
                if (guideOn) guided = true
                // A first message that only greets or thanks ("hi") needs no tool: a short prompt and no tool list, so
                // even a small model answers in seconds instead of reading the whole agent prompt first.
                val smallTalk = character == null && request.regenerate == null && !guideOn && request.prompt != null &&
                    earlierRequests().isEmpty() && stored.none { it.message.role == Role.Assistant } &&
                    atom.core.agent.SmallTalk.matches(request.prompt.orEmpty())
                // A question to answer in words ("What is 2 plus 2?") keeps the phone as it is: the tools that drive the
                // screen refuse and say to answer. Their specs stay the same, so the prompt's cached part does too.
                val plainQuestion = character == null && request.regenerate == null && !guideOn &&
                    atom.core.agent.PlainQuestion.matches(request.prompt.orEmpty(), routedGroups)

                val shell = graph.shell()
                val gathered = buildTools(settings.confirmActTools, shell)
                val tools = (character?.filterTools(gathered) ?: gathered)
                    .let { if (plainQuestion) atom.core.agent.PlainQuestion.guard(it) else it }
                this.tools = tools
                // A small core set goes with every request; the rest is loaded by the model when a task needs it.
                // Hints about on-demand tools go out with them instead of in every system prompt.
                // A line the task saved to memory keeps the conversation's earlier notes, so a follow-up reuses the
                // prompt the model already read; anything removed or changed is taken fresh (StableHints).
                val hints = stableHints.forRun(
                    id,
                    Features.all.mapNotNull { f -> runCatching { f.promptHint(app) }.getOrNull()?.let { f.id to it } } +
                        if (tools.any { t -> t.spec.name.startsWith("computer_") }) listOf("linked" to linkedComputerHint) else emptyList(),
                )
                val loadout = ToolFamilies.loadout(
                    tools = tools,
                    featureOf = toolFeature,
                    featureNotes = hints.filter { it.first in ToolFamilies.DEFERRED_HINTS }.toMap(),
                    toolNotes = Features.all.flatMap { f -> runCatching { f.toolNotes(app) }.getOrDefault(emptyMap()).entries }
                        .associate { it.key to it.value },
                )
                loadout.preload(history.messages)
                // A tiny on-device model (TinyModel) gets a short prompt of its own and at most one group of one-step
                // tools, offered directly: no core set, no enable_tools catalog, no preload. The full prompt drowns it.
                val tiny = engine.onDevice && engine.tinyModel
                val tinyTools = if (!tiny) emptyList<Tool>() else TinyModel.toolsFor(tools, TinyModel.groupFor(routedGroups)) { t ->
                    ToolGroups.groupsOf(t.spec.name, t.spec.description)
                }
                val registry = ToolRegistry(if (smallTalk) emptyList() else if (tiny) tinyTools else loadout.all)
                val exposure: ToolExposure = if (tiny || smallTalk) ToolExposure.All(registry) else loadout
                val autoCompact = settings.autoCompaction
                // A thinking request gets room for its reasoning as well as the answer (RoutedEngine.cloudOutputTokens).
                val baseConfig = engine.agentConfig(systemPrompt = "", tools = registry.specs, slowApprovals = settings.confirmActTools, effort = reasoningSetting, limits = limits)
                    // A regenerated reply is one model call, unless the original turn used tools: then the new one may
                    // use them again (only its final reply replaces the old one).
                    .let { c -> if (request.regenerate != null && !regenerateUsesTools()) c.copy(maxSteps = 1, wrapUpPrompt = null) else c }
                    .let { c -> if (request.regenerate != null) c.copy(maxSteps = minOf(c.maxSteps, REGENERATE_MAX_STEPS)) else c }
                    // A tiny model is no judge of its own work and has no room for one more request: its phone actions
                    // are still checked, without the end-of-task check.
                    .let { c -> if (tiny) c.copy(maxSteps = minOf(c.maxSteps, TinyModel.MAX_STEPS), verify = c.verify.copy(finalCheck = false)) else c }
                    // A spoken request has the user waiting: no send-back to check again before ATOM answers. The one
                    // short end check stays with a cloud model (a second or two), so a spoken "done" that the screen does
                    // not show is caught and said; an on-device model skips it, as it would take too long. Each action is
                    // still checked on the phone, and an unconfirmed one is still reported as such; approvals unchanged.
                    .let { c -> if (spoken) c.copy(verify = c.verify.copy(finalCheck = c.verify.finalCheck && !engine.onDevice, maxNudges = 0)) else c }
                    // Showing how changes nothing on the phone, so there is no result to check; a greeting has none either.
                    .let { c -> if (guideOn || smallTalk) c.copy(verify = c.verify.copy(finalCheck = false, maxNudges = 0)) else c }
                    .copy(contextWindow = window, autoCompact = autoCompact, ownPackage = app.packageName)
                // The groups the request most likely needs are loaded now, so the model rarely has to call
                // enable_tools first (small models almost never do). The load goes into the conversation as an
                // enable_tools call with its result (and the groups' notes): it persists with the conversation and
                // the system prompt, the cached prefix, stays the same from turn to turn.
                val preloaded = if (request.regenerate != null || tiny || smallTalk) null else atom.core.agent.ToolPreload.apply(
                    loadout,
                    // Showing how needs only the pointer: tools that would act refuse anyway, and a small model
                    // offered set_dark_mode tries it first.
                    if (guideOn) listOf("guide") else routedGroups,
                    baseConfig,
                ).asExchange(loadout, takenIds = stored.flatMap { m -> m.message.toolCalls.map { it.id } }.toSet())
                val basePrompt = if (tiny) {
                    TinyModel.systemPrompt(withTools = tinyTools.isNotEmpty(), today = SystemPrompt.today())
                } else if (smallTalk) {
                    atom.core.agent.SmallTalk.systemPrompt(SystemPrompt.today())
                } else {
                    SystemPrompt.build(
                        tier = shell.tier,
                        onDevice = engine.onDevice,
                        hints = hints.filter { it.first !in ToolFamilies.DEFERRED_HINTS }.map { it.second },
                        onDemandTools = loadout.loader != null,
                    )
                }
                val systemPrompt = (
                    character?.let { basePrompt + "\n\n" + it.prompt.systemWithPostHistory() }
                        ?: if (spoken && !tiny) basePrompt + "\n\n" + SystemPrompt.SPOKEN else basePrompt
                    ).let { p -> if (guideOn) p + "\n\n" + atom.core.guide.GuideIntent.PROMPT else p }
                // The clock time rides on the latest user message, so the system prompt (and the cached prefix) stays
                // the same all day. Character chats keep their own framing.
                // Steps that worked for a similar request before (LearnedSteps) go with this request only, as a hint.
                val learned = if (character == null && request.regenerate == null && learnsFrom(request.source) && !guideOn && !smallTalk) {
                    request.prompt?.let { p -> runCatching { LearnedSteps.match(p, LearnedSteps.load(learnedFile())) }.getOrNull() }
                } else {
                    null
                }
                learnedInUse = learned
                // Nearly the same request as one that taught the steps: the steps that need nothing new run again
                // without a model call for each, checked one by one; the model takes over at the first that does not
                // work, or after the last.
                val taken = stored.flatMap { m -> m.message.toolCalls.map { it.id } }.toSet() + listOfNotNull(preloaded?.first?.id)
                // The same request with other names or text in it ("a note called Packing" after "a note called
                // Groceries") runs the steps with those filled in.
                val learnedValues = learned?.let { LearnedReplay.values(request.prompt.orEmpty(), it) }
                val learnedReplay = learned
                    ?.takeIf { LearnedSteps.replayable(it) }
                    ?.takeIf { Accessibility.connected.value && (learnedValues != null || LearnedReplay.closeEnough(request.prompt.orEmpty(), it)) }
                    ?.let { r ->
                        if (learnedValues != null) {
                            atom.core.agent.Replay.of(r.filled, taken, learnedValues)
                        } else {
                            atom.core.agent.Replay.of(r.steps, taken)
                        }
                    }
                // Without learned steps, a request that starts by opening an installed app by its name ("Open the
                // Settings app and ...") gets that app opened before the model's first call.
                // A task another app of the suite handed over with a message the person already approved there: ATOM
                // sends exactly that first, so the model cannot change it on the way.
                val replay = if (guideOn || smallTalk) {
                    null
                } else {
                    atom.app.link.AgentLinkHost.firstStep(request.conversationId, taken)
                        ?: learnedReplay ?: openingFor(request, character == null, taken)
                        // Or a request that gives one web address ("summarize the top story on https://...") gets the page
                        // opened first, so the model reads it instead of searching the web for it.
                        ?: pageFor(request, character == null && !tiny, taken, routedGroups, registry)
                }
                // A replay tells the model itself what it did and what comes next, so the hint goes only without one.
                val messages = if (character == null) {
                    LearnedSteps.withHint(SystemPrompt.withTime(history.messages, history.storedIndex.map { stored.getOrNull(it)?.createdAt }), learned?.takeIf { learnedReplay == null }?.let(LearnedSteps::hint))
                } else {
                    history.messages
                }
                val config = baseConfig.copy(systemPrompt = systemPrompt)
                if (debuggable) logRequestSize(systemPrompt, messages, exposure.specs(), registry.specs, config)
                val notice = listOfNotNull(
                    fallbackNotice?.takeIf { roleSelection == null },
                    engine.notice,
                    if (window == null && autoCompact) app.getString(atom.app.R.string.run_window_unknown) else null,
                ).joinToString("\n").ifEmpty { null }
                if (fallbackNotice != null && roleSelection == null && request.regenerate == null) commit(StoredMessage.notice(fallbackNotice), modelVisible = false)
                // A small on-device model asked for browser or phone work: say plainly, once per conversation, that it
                // will probably not manage it. The run goes ahead anyway. A tiny one that got its one-step tools for
                // the request (an alarm, a setting) is not warned; one that got none is told what it can do.
                if (request.regenerate == null) {
                    val warning = app.getString(if (tiny) atom.app.R.string.run_tiny_model_task else atom.app.R.string.run_small_model_agent)
                    val warned = stored.any { it.kind == EntryKind.Notice && it.message.text == warning }
                    val warn = atom.core.agent.SmallModel.shouldWarn(engine.onDevice, engine.smallModel || tiny, request.prompt.orEmpty(), warned) &&
                        (!tiny || tinyTools.isEmpty())
                    if (warn) commit(StoredMessage.notice(warning), modelVisible = false)
                }
                contextWindow = config.usableWindow
                updateRun(id) { copy(phase = if (paused.value) RunPhase.Paused else RunPhase.Running, engineLabel = engine.label, onDevice = engine.onDevice, notice = notice) }

                // Subagents report progress through SubagentRuns; it keeps the wake lock and screen timers alive
                // during long subagent calls. Event-driven and scoped to this run.
                subagentWatch = scope.launch {
                    SubagentRuns.runs
                        .map { list -> list.filter { it.parentTaskId == runId }.sumOf { it.steps.size + it.text.length / 200 + it.status.ordinal } }
                        .distinctUntilChanged()
                        .drop(1)
                        .collect { graph.runPower.progress() }
                }

                stats = stats.withTurn()
                // Show-me mode rides on the run's context, so the tool gate sees it on every call.
                withContext(guide) {
                    Agent(engine.engine, registry, config, exposure).run(messages, toolContext, control, preloaded, replay).collect { handle(it) }
                }
                settle(RunOutcome.Completed)
            } catch (e: CancellationException) {
                withContext(NonCancellable) {
                    outcome = RunOutcome.Cancelled
                    finish()
                }
                throw e
            } catch (e: RouteException) {
                outcome = RunOutcome.Failed
                error = e.message
                settle(RunOutcome.Failed)
            } catch (e: Exception) {
                outcome = RunOutcome.Failed
                error = e.message ?: e::class.simpleName
                settle(RunOutcome.Failed)
            } finally {
                subagentWatch?.cancel()
                if (character != null) CharacterSession.endRun(id)
                withContext(NonCancellable) { cleanup() }
            }
        }

        private suspend fun prepare() {
            val now = System.currentTimeMillis()
            val loaded = request.base ?: graph.conversations.load(id)
            // A saved chat that cannot be read right now is never started over as a blank one (which would replace it).
            if (loaded == null && graph.conversations.isUnreadable(id)) {
                throw IllegalStateException(app.getString(atom.app.R.string.run_chat_unreadable))
            }
            val base = loaded ?: Conversation.empty(id, now)
            val withUser = if (request.prompt != null) {
                base.copy(
                    messages = base.messages + turnEntries(request, now),
                    title = base.title.ifBlank { Conversation.titleFrom(request.prompt.ifBlank { request.attachments.firstOrNull()?.name.orEmpty() }) },
                    updatedAt = now,
                )
            } else {
                base.copy(updatedAt = now)
            }
            conversation = withUser
            stats = withUser.stats
            stored.addAll(withUser.messages)
            turnStart = (stored.indexOfLast { it.isVisibleUser }).coerceAtLeast(0)
            publish()
            updateRun(id) { copy(turnStart = this@Execution.turnStart) }
            // A regeneration works on a truncated copy; the saved conversation stays whole until it finishes.
            if (request.regenerate != null) return
            graph.conversations.save(snapshot())
            graph.journal.begin(id, stored.size)
            journalOpen = true
        }

        /**
         * Adds the request's [atom.ui.feature.TurnContext] to this turn's user message in what the model sees: its
         * text as a separate outside-data part (never the user's own words), and its picture when the model can see
         * images. The stored record never holds either.
         */
        private fun withTurnContext(built: ModelHistory.View, vision: Boolean): ModelHistory.View {
            val context = request.context ?: return built
            val at = stored.indexOfLast { it.isVisibleUser }
            val pos = built.storedIndex.indexOf(at)
            if (pos < 0) return built
            val image = context.imageJpeg?.takeIf { vision && it.isNotEmpty() }
            val note = if (image != null) "\nThe attached screenshot is from the same moment." else ""
            val messages = built.messages.toMutableList()
            val msg = messages[pos]
            val parts = buildList<ContentPart> {
                addAll(msg.parts.filterIsInstance<ContentPart.Text>())
                add(atom.core.agent.OutsideText.part(context.source, context.text + note, context.private))
                addAll(msg.parts.filterIsInstance<ContentPart.Image>())
                if (image != null) add(ContentPart.Image("image/jpeg", java.util.Base64.getEncoder().encodeToString(image)))
            }
            messages[pos] = msg.copy(parts = parts)
            return ModelHistory.View(messages, built.storedIndex)
        }

        /**
         * Images the user attached, newest first, up to [keep] in all ([atom.core.agent.ModelLimits.imagesKept]): the
         * latest message's always (as before), and for a model with a large window those of earlier messages too, so
         * a follow-up question about an earlier photo still has it.
         */
        private suspend fun loadTurnImages(keep: Int): Map<Int, List<ContentPart.Image>> {
            val latest = stored.indexOfLast { it.isVisibleUser }
            if (latest < 0) return emptyMap()
            val out = LinkedHashMap<Int, List<ContentPart.Image>>()
            var left = maxOf(keep, 1)
            for (at in latest downTo 0) {
                if (left <= 0 || (keep <= 1 && at != latest)) break
                val s = stored[at]
                if (!s.isVisibleUser) continue
                // The latest message keeps all its images (up to the attachment cap); earlier ones fill what is left.
                val cap = if (at == latest) Attachments.MAX_IMAGES else minOf(left, Attachments.MAX_IMAGES)
                val paths = s.attachments.filter { it.kind == AttachmentKind.Image }.take(cap)
                if (paths.isEmpty()) continue
                val images = paths.mapNotNull { Attachments.loadImage(it.path) }
                if (images.isEmpty()) continue
                out[at] = images
                left -= images.size
            }
            return out
        }

        /** Whether the turn of the reply being regenerated called tools before it answered. */
        private fun regenerateUsesTools(): Boolean {
            val r = request.regenerate ?: return false
            val messages = r.original.messages
            val start = messages.subList(0, r.answerIndex.coerceAtMost(messages.size)).indexOfLast { it.isVisibleUser }
            if (start < 0) return false
            return (start until r.answerIndex.coerceAtMost(messages.size)).any { messages[it].message.toolCalls.isNotEmpty() }
        }

        /** Tool name -> id of the feature that gave it, for routing feature hints to on-demand tool groups. */
        private val toolFeature = HashMap<String, String>()

        private val debuggable: Boolean
            get() = (app.applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) != 0

        /** Debug builds only: where the first request's tokens go, and what sending every tool would cost. */
        private fun logRequestSize(systemPrompt: String, messages: List<ChatMessage>, offered: List<ToolSpec>, all: List<ToolSpec>, config: atom.core.agent.AgentConfig) {
            runCatching {
                val packed = ContextPacker.pack(systemPrompt, messages, config.packing)
                val label = { s: ToolSpec -> ToolFamilies.groupLabel(s.name, s.description) }
                val first = atom.core.agent.RequestSize.of(packed, offered, label)
                val every = atom.core.agent.RequestSize.of(packed, all.filter { it.name != atom.core.tool.ToolLoadout.LOADER }, label)
                android.util.Log.d("AtomContext", "first " + first.describe())
                android.util.Log.d("AtomContext", "if every tool were sent " + every.describe())
                android.util.Log.d("AtomContext", "window ${config.contextWindow} usable ${config.usableWindow} compact at ${config.usableWindow?.let { (it * config.compactAt).toInt() }}")
            }
        }

        /**
         * In the system prompt only while a linked computer is connected: a small model asked about a file "on my
         * computer" otherwise reached for the phone's own file tools.
         */
        private val linkedComputerHint = "Linked computer: the user's computer is connected. For anything on it (" +
            "\"my computer\", \"my laptop\", \"my PC\", \"my Mac\", its Documents, Downloads or Desktop) use the computer_* tools " +
            "directly; file_*, shell and terminal tools work on this phone only. To show the user how to do something on " +
            "the computer, or to do it there while they watch, use computer_live when it is offered."

        private suspend fun buildTools(confirmAct: Boolean, shell: atom.device.ShellExecutor): List<Tool> {
            val origin = java.util.IdentityHashMap<Tool, ToolOrigin>()
            fun Tool.from(feature: String) { toolFeature.putIfAbsent(spec.name, feature) }
            val gathered = DeviceTools.create(app, shell).onEach { origin[it] = ToolOrigin.Device; it.from("device") } +
                LinuxTools.create(app).onEach { origin[it] = ToolOrigin.Linux; it.from("linux") } +
                Features.all.flatMap { f ->
                    val o = originOf(f.id)
                    runCatching { f.tools(app) }.getOrDefault(emptyList()).onEach { origin[it] = o; it.from(f.id) }
                } +
                // The linked computer's files, links and terminal, while one is connected (Settings > Linked devices).
                atom.app.linked.LinkedService.computerTools().onEach { origin[it] = ToolOrigin.Other; it.from("linked") }
            val caps = request.capabilities
            val base = if (caps == null) gathered else CapabilityTools.filter(gathered, caps) { t -> familyOf(t, origin[t] ?: ToolOrigin.Other) }
            val wrapped = RunTools.wrap(atom.app.linked.ComputerFirst.wrap(base), confirmAct)
            val runScoped = listOf(HistorySearch.tool { ModelHistory.searchable(stored.toList()) }, releaseTool())
                .let { list -> if (caps == null) list else CapabilityTools.filter(list, caps) { familyOf(it, ToolOrigin.Other) } }
            return (runScoped + wrapped).distinctBy { it.spec.name }.onEach { riskOf[it.spec.name] = it.risk; toolOf[it.spec.name] = it }
        }

        private fun originOf(featureId: String): ToolOrigin = ToolFamilies.originOf(featureId)

        private fun familyOf(tool: Tool, origin: ToolOrigin) = ToolFamilies.familyOf(tool, origin)

        private fun releaseTool(): Tool = object : Tool {
            override val spec = ToolSpec(
                name = RUN_SCOPED.first(),
                description = "Give phone control back so the user or another task can use the screen. Call it once you " +
                    "no longer need to read or operate the phone UI for this task.",
                parameters = schema(),
            )
            override val risk = Risk.Read
            override suspend fun run(args: JsonObject, ctx: ToolContext): ToolResult {
                lease.release(runId)
                return ToolResult.ok("Phone control released. Calling a screen tool again waits for control.")
            }
        }

        private suspend fun handle(event: AgentEvent) {
            when (event) {
                is AgentEvent.Text -> {
                    pendingText.append(event.delta)
                    scheduleFlush()
                }
                is AgentEvent.Reasoning -> {
                    pendingReasoning.append(event.delta)
                    scheduleFlush()
                }
                is AgentEvent.Retrying -> {
                    if (event.discardPartial) {
                        pendingText.clear()
                        pendingReasoning.clear()
                        updateRun(id) { copy(stream = StreamState()) }
                    }
                    val notice = RetryNotice(event.attempt, event.maxAttempts, System.currentTimeMillis() + event.delayMs, event.reason)
                    hostedCalls.clear()
                    updateRun(id) { copy(retry = notice, hostedTool = null) }
                }
                is AgentEvent.ModelCall -> {
                    stats = stats.withModelCall(event.stats).withCost(ModelPrices.costMicros(app, event.stats))
                    hostedCalls.clear()
                    updateRun(id) { copy(retry = null, hostedTool = null) }
                    graph.runPower.progress()
                }
                is AgentEvent.Usage -> updateRun(id) { copy(inputTokens = event.inputTokens, outputTokens = event.outputTokens) }
                is AgentEvent.Appended -> appended(event.message, event.info)
                is AgentEvent.ToolStarted -> {
                    flushStream()
                    judge(event.call)?.let { callRisk[event.call.id] = it }
                    updateRun(id) {
                        copy(
                            currentTool = event.call.name,
                            stream = stream.copy(runningCallId = event.call.id, runningSince = System.currentTimeMillis(), conversationId = id),
                        )
                    }
                }
                is AgentEvent.ToolFinished -> {
                    stats = stats.withTool(event.durationMs, event.result.isError)
                    updateRun(id) { copy(currentTool = null, stream = stream.copy(runningCallId = null, runningSince = null)) }
                    graph.runPower.progress()
                }
                is AgentEvent.ContextUsage -> {
                    contextTokens = event.usedTokens
                    if (event.windowTokens != null) contextWindow = event.windowTokens
                    publish()
                }
                AgentEvent.Compacting -> updateRun(id) { copy(compacting = true) }
                is AgentEvent.HostedTool -> {
                    // One slot per call: a call finishing leaves "Running X" up while another is still running.
                    val showing = hostedCalls.update(event.kind, event.running, event.callId)
                    updateRun(id) { copy(hostedTool = showing) }
                }
                is AgentEvent.Compacted -> {
                    val at = view.getOrElse(event.summarizedCount) { stored.size }
                    val entry = StoredMessage.summary(event.summary)
                    stored.add(at, entry)
                    for (k in view.indices) if (view[k] >= at) view[k] = view[k] + 1
                    val kept = view.drop(event.summarizedCount)
                    view.clear()
                    view += at
                    view += kept
                    if (journalOpen) graph.journal.insert(id, at, entry)
                    stats = stats.withCompaction(event.cost, event.tokensBefore, event.tokensAfter)
                    updateRun(id) { copy(compacting = false) }
                    publish()
                }
                is AgentEvent.CompactionFailed -> {
                    updateRun(id) { copy(compacting = false) }
                    commit(StoredMessage.notice(app.getString(atom.app.R.string.run_compaction_failed, event.reason)), modelVisible = false)
                }
                is AgentEvent.Done -> {
                    flushStream()
                    finalText = event.finalText
                    outcome = when (event.reason) {
                        StopReason.Completed -> RunOutcome.Completed
                        StopReason.StepLimit, StopReason.Stuck -> RunOutcome.StepLimit
                        StopReason.OutputLimit -> RunOutcome.OutputLimit
                    }
                    stuck = event.reason == StopReason.Stuck
                    verdict = event.verdict
                }
                is AgentEvent.Failed -> {
                    if (event.failure == atom.core.llm.LlmFailure.Unreadable) {
                        // A runaway loop of symbols: not kept as an answer, and not sent back to the model next turn.
                        flushJob?.cancel()
                        pendingText.clear()
                        pendingReasoning.clear()
                        updateRun(id) { copy(stream = StreamState()) }
                    } else {
                        flushStream()
                    }
                    outcome = RunOutcome.Failed
                    error = event.message
                }
            }
        }

        private fun appended(message: ChatMessage, info: MessageInfo) {
            val now = System.currentTimeMillis()
            val entry = when (message.role) {
                Role.Assistant -> {
                    flushJob?.cancel()
                    pendingText.clear()
                    pendingReasoning.clear()
                    updateRun(id) { copy(stream = stream.copy(text = "", reasoning = "", reasoningStartedAt = null, reasoningEndedAt = null)) }
                    StoredMessage(
                        message,
                        reasoning = info.reasoning,
                        reasoningMs = info.reasoningMs,
                        hidden = info.internal,
                        createdAt = now,
                        searchSuggestions = info.searchSuggestions,
                    )
                }
                Role.Tool -> StoredMessage(
                    message = if (info.sensitive) Scrubber.scrub(message) else stripImages(message),
                    durationMs = info.durationMs,
                    isError = info.isError,
                    hidden = info.internal,
                    risk = message.toolCallId?.let { callRisk.remove(it) } ?: message.toolName?.let { riskOf[it] },
                    createdAt = now,
                )
                else -> if (info.steering) {
                    val q = pendingSteer.removeFirstOrNull()
                    StoredMessage(ChatMessage.user(q?.text ?: message.text), attachments = pendingAttachments.removeFirstOrNull().orEmpty(), steering = true, createdAt = now)
                } else {
                    StoredMessage(message, hidden = info.internal, createdAt = now)
                }
            }
            commit(entry, modelVisible = true)
            if (message.role == Role.Assistant || message.role == Role.Tool) graph.runPower.progress()
        }

        private val riskOf = HashMap<String, Risk>()
        private val toolOf = HashMap<String, Tool>()

        /** The risk each running call was judged at (a shell's `ls` is not marked like its `rm -rf`). */
        private val callRisk = HashMap<String, Risk>()

        private fun judge(call: atom.core.llm.ToolCall): Risk? {
            val tool = toolOf[call.name] ?: return null
            return runCatching {
                val args = if (call.argumentsJson.isBlank()) JsonObject(emptyMap()) else Json.parseToJsonElement(call.argumentsJson).jsonObject
                tool.riskFor(args)
            }.getOrNull()
        }

        private fun commit(entry: StoredMessage, modelVisible: Boolean) {
            stored += entry
            if (modelVisible) view += stored.lastIndex
            if (journalOpen) graph.journal.append(id, entry)
            publish()
        }

        suspend fun applyMeta(change: (Conversation) -> Conversation) = withContext(dispatcher) {
            if (!::conversation.isInitialized) return@withContext
            conversation = conversation.withMetaOf(change(conversation))
            publish()
        }

        private fun snapshot(): Conversation = conversation.copy(
            messages = stored.toList(),
            stats = stats,
            contextTokens = contextTokens ?: conversation.contextTokens,
            contextWindow = contextWindow ?: conversation.contextWindow,
            updatedAt = System.currentTimeMillis(),
        )

        private fun publish() {
            val snap = snapshot()
            updateRun(id) { copy(conversation = snap) }
        }

        private fun scheduleFlush() {
            if (flushJob?.isActive == true) return
            flushJob = scope.launch(dispatcher) {
                delay(TEXT_FLUSH_MS)
                flushStream()
            }
        }

        private fun flushStream() {
            if (pendingText.isEmpty() && pendingReasoning.isEmpty()) return
            val text = pendingText.toString()
            val reasoning = pendingReasoning.toString()
            pendingText.clear()
            pendingReasoning.clear()
            val now = System.currentTimeMillis()
            updateRun(id) {
                val s = stream
                copy(
                    stream = s.copy(
                        text = s.text + text,
                        reasoning = s.reasoning + reasoning,
                        reasoningStartedAt = s.reasoningStartedAt ?: if (reasoning.isNotEmpty()) now else null,
                        reasoningEndedAt = s.reasoningEndedAt ?: if (text.isNotEmpty() && (s.reasoning.isNotEmpty() || reasoning.isNotEmpty())) now else null,
                    ),
                )
            }
        }

        private suspend fun requestApproval(ask: atom.core.tool.ApprovalRequest): Boolean {
            if (shellGrant.covers(ask)) return true
            val grantable = shellGrant.grantable(ask)
            val approvalId = approvalSeq.incrementAndGet()
            val deferred = CompletableDeferred<Boolean>()
            approvals[approvalId] = deferred
            myApprovals += approvalId
            val limits = runLimits
            val wait = limits.approvalWaitMs
            val pauses = limits.overrides.approvalPausesRun
            val pending = PendingApproval(
                approvalId,
                ask.action,
                System.currentTimeMillis() + wait,
                reason = ask.reason,
                taskGrantable = grantable,
                pausesOnTimeout = pauses,
            )
            updateRun(id) { copy(pending = pending, phase = RunPhase.WaitingForApproval, stream = stream.copy(awaitingApproval = true)) }
            // Nothing runs while the user decides: the wake lock is let go until the answer comes.
            awaitingApproval = true
            refreshHolds()
            var parkedRun = false
            val approved = try {
                ApprovalWait.await(deferred, wait, pauses) {
                    parkedRun = true
                    // Nobody answered in time: the run pauses (no tool runs, no model call) and the question stays
                    // open, so the user can answer whenever they come back. The approval notification says so.
                    val parked = pending.copy(expiresAtMillis = System.currentTimeMillis() + ApprovalWait.PARKED_MS, parked = true)
                    pause(id)
                    updateRun(id) { copy(pending = parked, phase = RunPhase.Paused) }
                }
            } finally {
                awaitingApproval = false
                // The run paused only because nobody answered: the answer picks it up again.
                if (parkedRun && paused.value) resume(id)
                refreshHolds()
                approvals.remove(approvalId)
                myApprovals -= approvalId
                updateRun(id) {
                    copy(
                        pending = null,
                        phase = if (paused.value) RunPhase.Paused else RunPhase.Running,
                        stream = stream.copy(awaitingApproval = false),
                    )
                }
            }
            return approved
        }

        /**
         * Ends the run after the agent returned or failed. Stop can surface as an ordinary failure (a stream or tool
         * that reports its cancelled call as an error) or arrive just after the agent finished: then the run counts
         * as stopped, and saving runs to the end anyway, so the partial history is kept.
         */
        private suspend fun settle(fallback: RunOutcome) {
            val stopped = !currentCoroutineContext().isActive
            withContext(NonCancellable) {
                if (stopped) {
                    outcome = RunOutcome.Cancelled
                    error = null
                } else if (outcome == null) {
                    outcome = fallback
                }
                finish()
            }
        }

        private suspend fun finish() {
            atom.ui.feature.PhonePace.end(runId)
            flushJob?.cancel()
            if (!::conversation.isInitialized) {
                saved = false
                // Read here, not inside the lambda, where outcome and error would be the old LiveRun's own.
                val end = RunEnd(outcome, error, finalText)
                updateRun(id) { end.applyEarly(this) }
                return
            }
            val live = _live.value[id]
            val partial = (live?.stream?.text.orEmpty() + pendingText).trim()
            val partialReasoning = (live?.stream?.reasoning.orEmpty() + pendingReasoning).trim()
            pendingText.clear()
            pendingReasoning.clear()
            if (partial.isNotEmpty() || partialReasoning.isNotEmpty()) {
                stored += StoredMessage(ChatMessage.assistant(partial), reasoning = partialReasoning.ifEmpty { null }, createdAt = System.currentTimeMillis())
            }
            // No words for the user at the end (stopped, failed, a limit, or only thinking and tool calls): a short
            // summary from the run's own steps. Built before open calls are closed, so a call still running counts as
            // unfinished; stored after them, so each call keeps its result right after it.
            val summary = if (request.regenerate == null && !RunSummary.answerShown(stored)) RunSummary.build(stored, turnStart, outcome, stuck) else null
            stored += ModelHistory.closeOpenCalls(stored, if (outcome == RunOutcome.Cancelled) STOPPED_RESULT else INTERRUPTED_RESULT)
            if (summary != null) {
                stored += StoredMessage(ChatMessage.assistant(summary), createdAt = System.currentTimeMillis())
                if (finalText.isNullOrBlank()) finalText = summary
            }
            if (live?.compacting == true && outcome == RunOutcome.Cancelled) {
                stored += StoredMessage.notice(app.getString(atom.app.R.string.run_compaction_stopped))
            }
            val subagents = SubagentRuns.forTask(runId)
            if (subagents.isNotEmpty()) {
                stats = stats.withSubagents(
                    subagents.size,
                    subagents.sumOf { it.toolCalls },
                    subagents.sumOf { it.inputTokens.toLong() },
                    subagents.sumOf { it.outputTokens.toLong() },
                )
            }
            when (outcome) {
                RunOutcome.Completed -> if (request.regenerate == null && !RunSummary.answerShown(stored)) {
                    stored += StoredMessage.notice(app.getString(atom.app.R.string.run_no_text))
                }
                RunOutcome.Cancelled -> stored += StoredMessage.notice(app.getString(atom.app.R.string.run_stopped))
                RunOutcome.Failed -> stored += StoredMessage.notice(error ?: app.getString(atom.app.R.string.run_failed)).copy(isError = true)
                RunOutcome.StepLimit -> stored += StoredMessage.notice(app.getString(if (stuck) atom.app.R.string.run_stuck else atom.app.R.string.run_step_limit))
                // Reached only after the agent's own retry also ran out of room; the chat offers Continue for it.
                RunOutcome.OutputLimit -> stored += StoredMessage.notice(app.getString(atom.app.R.string.run_output_limit))
                else -> Unit
            }
            if (outcome == RunOutcome.Completed || outcome == RunOutcome.StepLimit) verdict?.let { v ->
                val res = when (v.status) {
                    atom.core.agent.TaskStatus.Verified -> atom.app.R.string.run_verified
                    atom.core.agent.TaskStatus.NotVerified -> atom.app.R.string.run_not_verified
                    atom.core.agent.TaskStatus.Failed -> atom.app.R.string.run_check_failed
                }
                stored += StoredMessage.notice(app.getString(res, v.evidence)).copy(isError = v.status == atom.core.agent.TaskStatus.Failed)
            }
            // A phone task checked and found done teaches its steps for next time (LearnedSteps).
            if (outcome == RunOutcome.Completed && verdict?.status == atom.core.agent.TaskStatus.Verified && request.regenerate == null &&
                learnsFrom(request.source) && !guided
            ) {
                request.prompt?.let { prompt -> learn(prompt, stored.drop(turnStart.coerceIn(0, stored.size))) }
            }
            // The finished task goes to Engram, the journal, so the next task on any device starts from it.
            if (request.regenerate == null && (outcome == RunOutcome.Completed || outcome == RunOutcome.StepLimit)) {
                val run = stored.drop(turnStart.coerceIn(0, stored.size))
                val usedTools = run.any { it.kind == EntryKind.Message && it.message.toolCalls.isNotEmpty() }
                val ended = when {
                    outcome == RunOutcome.StepLimit -> "ran out of steps"
                    verdict?.status == atom.core.agent.TaskStatus.Verified -> "done and checked"
                    verdict?.status == atom.core.agent.TaskStatus.Failed -> "checked and not done"
                    else -> "done, not checked"
                }
                val learned = outcome == RunOutcome.Completed && verdict?.status == atom.core.agent.TaskStatus.Verified && learnsFrom(request.source)
                atom.app.link.EngramContext.session(
                    request.prompt, ended, finalText?.take(400), usedTools, learned, System.currentTimeMillis(),
                    always = atom.app.link.AgentLinkHost.isLinkRun(id),
                    workId = atom.app.link.AgentLinkHost.workIdOf(id),
                )
                    ?.let { atom.app.link.EngramContext.recordSession(app, it) }
            }
            // Steps that led a run astray count against themselves: it ran out of steps, or its check found the task
            // not done. A run the user stopped, or one that failed on a network or model error, says nothing about them.
            val failedRun = outcome == RunOutcome.StepLimit ||
                (outcome == RunOutcome.Completed && verdict?.status == atom.core.agent.TaskStatus.Failed)
            learnedInUse?.takeIf { failedRun }?.let { r -> runCatching { LearnedSteps.recordMiss(learnedFile(), r) } }
            // Engram keeps a copy of the routines and hears how each one did.
            if (outcome == RunOutcome.Completed || outcome == RunOutcome.StepLimit) {
                learnedInUse?.let { r -> runCatching { atom.app.link.EngramBackup.routineUsed(app, r, if (failedRun) "failed" else "done") } }
            }
            val final = request.regenerate?.let { regenerated(it) } ?: snapshot()
            saved = runCatching { graph.conversations.save(final) }.isSuccess
            if (saved && journalOpen) {
                graph.journal.finish(id)
                journalOpen = false
            }
            // A failed save keeps the turn on screen with a notice; nothing pretends it was stored.
            val shown = if (saved) final else final.copy(messages = final.messages + StoredMessage.notice(app.getString(atom.app.R.string.run_save_failed)).copy(isError = true))
            // Read here, not inside the lambda, where outcome, error, finalText and verdict would be the old LiveRun's own.
            val end = RunEnd(outcome, error, finalText)
            val checked = verdict?.takeIf { outcome == RunOutcome.Completed || outcome == RunOutcome.StepLimit }
            // Read before the cleanup below takes the left-over message to run it next.
            val followUp = outcome != RunOutcome.Cancelled && queues[id]?.items?.value?.isNotEmpty() == true
            updateRun(id) { end.applyTo(this, shown).copy(verdict = checked, followUp = followUp) }
            if (outcome == RunOutcome.Completed && request.regenerate == null) titleCandidate = final
            if (outcome == RunOutcome.Completed && request.source == RunSource.Chat) autoReadAloud(final, finalText, request.regenerate?.answerIndex)
            pruneFinished()
        }

        /**
         * The saved conversation after a character-reply regeneration: the original record with the reply switched
         * to the new candidate. Anything else (failure, stop, no text) leaves the original untouched.
         */
        private suspend fun regenerated(r: Regenerate): Conversation {
            val original = r.original.copy(updatedAt = System.currentTimeMillis(), stats = stats)
            val target = original.messages.getOrNull(r.answerIndex) ?: return original
            val reply = stored.drop(turnStartOfRegenerate(r)).lastOrNull { it.message.role == Role.Assistant && it.message.toolCalls.isEmpty() }
                ?.message?.text?.trim()
            if (outcome == RunOutcome.Failed) {
                return original.copy(messages = original.messages + StoredMessage.notice(error ?: app.getString(atom.app.R.string.run_failed)).copy(isError = true))
            }
            if (outcome != RunOutcome.Completed) {
                return original.copy(messages = original.messages + StoredMessage.notice(app.getString(atom.app.R.string.run_regenerate_interrupted)))
            }
            if (reply.isNullOrEmpty()) return original
            val set = runCatching { CharacterSession.addCandidate(id, target.createdAt.toString(), target.message.text, reply) }.getOrNull()
            val text = set?.current ?: reply
            return original.copy(
                messages = original.messages.mapIndexed { i, s ->
                    if (i == r.answerIndex) s.copy(message = ChatMessage.assistant(text), reasoning = null, reasoningMs = null) else s
                },
            )
        }

        private fun turnStartOfRegenerate(r: Regenerate): Int = r.answerIndex.coerceAtMost(stored.size)

        private suspend fun generateTitle(final: Conversation) {
            if (final.titleSource != TitleSource.Placeholder) return
            val user = final.messages.firstOrNull { it.isVisibleUser }?.message?.text ?: return
            val answer = final.messages.lastOrNull { it.message.role == Role.Assistant && it.message.toolCalls.isEmpty() && it.message.text.isNotBlank() }
                ?.message?.text ?: return
            val choice = runCatching { graph.modelRoles.titleModel(final.selection ?: selectionUsed) }.getOrNull() ?: return
            var extra: RoutedEngine? = null
            try {
                val engine = runCatching { graph.router.acquire(choice.selection, hostedSearch = false) }.getOrNull()?.also { extra = it } ?: return
                val reasoning = if (choice.reasoning == null && ReasoningSupport.of(engine.reasoning.supported, engine.reasoning.levels).canDisable) {
                    ReasoningEffort.Off
                } else {
                    choice.reasoning
                }
                val title = withTimeoutOrNull(TITLE_TIMEOUT_MS) {
                    // A model that thinks (it cannot be switched off, or a level was chosen) gets room to think first.
                    val thinks = reasoning != ReasoningEffort.Off && engine.reasoning.supported
                    runCatching { TitleGenerator.generate(engine.engine, TitleGenerator.request(engine.model, user, answer, reasoning, thinks)) }.getOrNull()
                } ?: return
                // Through editConversation, so a turn that started meanwhile keeps the title when it saves.
                val updated = editConversation(id) { c ->
                    if (c.titleSource == TitleSource.Placeholder) c.copy(title = title, titleSource = TitleSource.Generated) else c
                } ?: return
                if (!isRunning(id)) updateRun(id) { copy(conversation = conversation.copy(title = updated.title, titleSource = updated.titleSource)) }
            } finally {
                extra?.let { graph.router.release(it) }
            }
        }

        private suspend fun cleanup() {
            myApprovals.forEach { approvals.remove(it)?.cancel() }
            selectionUsed = routed?.selection
            val engine = routed
            routed = null
            lease.release(runId)
            byRunId.remove(runId)
            // The run already shows as finished, so the conversation is freed before the engine is handed back:
            // release can wait on the router's lock, and an edit or regenerate in that gap must not be refused.
            val next = synchronized(lock) {
                executions.remove(id)
                // A message typed while the run worked runs next however the run ended (done, out of steps, an
                // error), so it is never left waiting unseen; only Stop keeps it queued for "Send now" or Remove.
                if (outcome != null && outcome != RunOutcome.Cancelled) queue(id).pollNext() else null
            }
            engine?.let { graph.router.release(it) }
            refreshHolds()
            if (next != null) {
                val base = _live.value[id]?.conversation
                send(base, next.text, takeQueuedAttachments(id, next), request.source)
            }
            // Titles are written off the run's critical path, so the conversation is free for the next turn at once.
            titleCandidate?.let { final -> scope.launch { generateTitle(final) } }
        }

        private var selectionUsed: EngineSelection? = null

        private fun stripImages(msg: ChatMessage): ChatMessage =
            if (msg.parts.none { it is ContentPart.Image }) msg else msg.copy(parts = msg.parts.filterIsInstance<ContentPart.Text>())
    }

    internal companion object {
        /** Model calls a regenerated reply that uses tools may take. */
        const val REGENERATE_MAX_STEPS = 30
        const val NOTIFY_ASK_AFTER_MS = 8_000L
        const val TITLE_TIMEOUT_MS = 20_000L
        const val KEEP_FINISHED = 6
        val RUN_SCOPED = setOf("release_phone_control")

        /** Messages at the end of the history whose tool calls count as "recently used" for tool routing. */
        const val RECENT_FOR_ROUTING = 8

        /** About two frames at 60 Hz: smooth to the eye, far fewer recompositions than per token. */
        const val TEXT_FLUSH_MS = 32L

        const val STOPPED_RESULT = "[Stopped by the user before this finished. Outcome unknown.]"
        const val INTERRUPTED_RESULT = "[Interrupted: ATOM was closed before this finished. Outcome unknown.]"
    }
}

/** This conversation with [other]'s own settings (title, pin, model, reasoning); its messages stay as they are. */
internal fun Conversation.withMetaOf(other: Conversation): Conversation = copy(
    title = other.title,
    titleSource = other.titleSource,
    pinned = other.pinned,
    selection = other.selection,
    reasoningEnabled = other.reasoningEnabled,
    reasoningEffort = other.reasoningEffort,
)
