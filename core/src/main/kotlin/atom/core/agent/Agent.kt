package atom.core.agent

import atom.core.llm.SearchSuggestions
import atom.core.llm.ChatMessage
import atom.core.llm.ContentPart
import atom.core.llm.FinishReason
import atom.core.llm.LlmEngine
import atom.core.llm.LlmErrors
import atom.core.llm.LlmEvent
import atom.core.llm.LlmException
import atom.core.llm.LlmFailure
import atom.core.llm.LlmRequest
import atom.core.llm.PromptedToolEngine
import atom.core.llm.PromptedTools
import atom.core.llm.ToolSpec
import atom.core.llm.ReasoningEffort
import atom.core.llm.TextOrigin
import atom.core.llm.ToolCall
import atom.core.tool.Risk
import atom.core.tool.Tool
import atom.core.tool.ToolArgumentException
import atom.core.tool.ToolContext
import atom.core.tool.ToolExposure
import atom.core.tool.ToolRegistry
import atom.core.tool.ToolResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.FlowCollector
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.takeWhile
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject

data class AgentConfig(
    val model: String,
    val systemPrompt: String,
    val maxSteps: Int = 30,
    val maxOutputTokens: Int = 2048,
    val reasoning: ReasoningEffort? = null,
    val toolTimeoutMs: Long = 60_000,
    /** Retries of a transient model failure; waits double from [retryDelayMs] (2 s, 4 s, 8 s by default). */
    val maxRetries: Int = 3,
    val context: ContextPolicy = ContextPolicy(),
    val retryDelayMs: Long = 2_000,
    /** The model's context window in tokens. Null means unknown: usage is still reported, auto-compaction is off. */
    val contextWindow: Int? = null,
    val autoCompact: Boolean = true,
    /** Fraction of the usable window at which the conversation is compacted automatically. */
    val compactAt: Double = ContextMeter.DEFAULT_COMPACT_AT,
    /**
     * When the run stops before the model finished (the step budget ran out, or the loop guard found it stuck), this
     * is sent as an internal user turn, after a sentence saying why, in one more model call with no tools, so the
     * model reports what it did, what it found and what is left instead of the run ending without an answer. Null
     * ends the run with a fixed notice.
     */
    val wrapUpPrompt: String? = Agent.WRAP_UP,
    /** Whether the loop guard may end a run that keeps repeating itself without new information. */
    val stopWhenStuck: Boolean = true,
    /**
     * When an answer is cut off by the output limit, one more request without tools before the run ends with
     * [StopReason.OutputLimit]: a model that spent the whole budget thinking is asked for its answer now
     * ([ANSWER_NOW][Agent.ANSWER_NOW]), and a cut-off answer is continued once ([Agent.CONTINUE_CUT]).
     */
    val recoverOutputLimit: Boolean = true,
    /**
     * Reasoning for that request: thinking off, or the lightest level, where the model allows it, so the answer gets
     * the room the reasoning took. Null sends the model default.
     */
    val briefReasoning: ReasoningEffort? = null,
    /** Size limits that follow the model (compaction summary, its transcript); see [ModelLimits]. */
    val limits: ModelLimits = ModelLimits.Default,
    /** Checking phone actions before the run reports them done; see [VerifyPolicy] and [ActionLedger]. */
    val verify: VerifyPolicy = VerifyPolicy(),
    /**
     * When the model ends the run with no text for the user (only tool calls before, only thinking, or nothing: some
     * thinking models put the whole reply in their reasoning), it is asked once more, without tools, for a short final
     * answer ([Agent.FINAL_ANSWER]).
     */
    val askForAnswer: Boolean = true,
    /**
     * Every this many steps the model gets an internal check-in ([Agent.CHECK_IN]): take stock, and stop and tell the
     * user plainly when the request can't be done on this phone or isn't getting closer. 0 turns it off.
     */
    val checkInEvery: Int = 0,
    /**
     * ATOM's own package: screen reads of ATOM itself are left out when [SeenScreens] judges whether a run keeps
     * looking at screens it has already seen (its status line changes with every step). Null counts every read.
     */
    val ownPackage: String? = null,
) {
    /**
     * What one prompt may actually use: the model window minus room for the answer, or the policy's deliberate
     * cap when one is set and smaller. Null when the window is unknown.
     */
    val usableWindow: Int?
        get() = contextWindow?.takeIf { it > 0 }?.let { w ->
            // A shared on-device window: the prompt (messages and tools) may use all of it but the answer. The
            // messages' own cap ([ContextPolicy.budgetTokens]) is about packing, not about when to compact.
            context.sharedWindow?.takeIf { it > 0 }?.let { s -> ContextPolicy.promptBudget(minOf(w, s), maxOutputTokens) }
                ?: context.budgetTokens?.let { minOf(w, it) }
                ?: ContextPolicy.promptBudget(w, maxOutputTokens)
        }

    /** The packing policy with its budget resolved: the deliberate cap, else the usable window, else a generous default. */
    val packing: ContextPolicy
        get() = if (context.budgetTokens != null) context else context.copy(budgetTokens = usableWindow ?: ContextPolicy.UNKNOWN_WINDOW_BUDGET)

    /**
     * The packing policy for one request that offers [tools]: with a [ContextPolicy.sharedWindow] the messages get
     * what the tools (as [PromptedTools] writes them into the prompt) and the answer leave of it, otherwise [packing].
     */
    fun packingFor(tools: List<ToolSpec>): ContextPolicy {
        val shared = context.sharedWindow?.takeIf { it > 0 } ?: return packing
        val cap = maxOf(context.budgetTokens ?: shared, ContextPolicy.SHARED_MIN_BUDGET)
        val left = messageRoom(tools)
        if (left >= ContextPolicy.SHARED_MIN_BUDGET) return context.copy(budgetTokens = left.coerceAtMost(cap))
        // Over-full (the agent already dropped what optional tools it could): the request must still fit, so the
        // history shrinks instead: less budget, only the newest tool result in full, shorter results.
        return context.copy(
            budgetTokens = left.coerceAtLeast(ContextPolicy.SHARED_FLOOR),
            keepFullToolResults = 1,
            maxToolResultChars = minOf(context.maxToolResultChars, ContextPolicy.SHARED_FLOOR_RESULT_CHARS),
            compactedToolResultChars = minOf(context.compactedToolResultChars, 80),
        )
    }

    /** What a shared window leaves for the messages after the answer, [tools] and the margin; unbounded without one. */
    fun messageRoom(tools: List<ToolSpec>): Int {
        val shared = context.sharedWindow?.takeIf { it > 0 } ?: return Int.MAX_VALUE
        return shared - maxOutputTokens - toolTokens(tools) - ContextPolicy.SHARED_MARGIN
    }

    /** What [tools] cost in the prompt: as [PromptedTools] writes them with a shared window, else as JSON schemas. */
    fun toolTokens(tools: List<ToolSpec>): Int {
        val shared = context.sharedWindow?.takeIf { it > 0 } ?: return ContextPacker.estimateTools(tools)
        return if (tools.isEmpty()) 0 else ContextPacker.estimate(PromptedTools.instructions(tools, PromptedTools.compact(shared)))
    }

    fun retryDelay(attempt: Int): Long = (retryDelayMs shl attempt.coerceIn(0, 10)).coerceAtMost(retryDelayMs * 8)

    /**
     * The wait before retry [attempt]: what the provider asked for in Retry-After (never shorter than the usual
     * backoff, never longer than [MAX_RETRY_AFTER_MS]), else the usual backoff.
     */
    fun retryWait(attempt: Int, retryAfterMs: Long?): Long {
        val backoff = retryDelay(attempt)
        val asked = retryAfterMs?.takeIf { it > 0 } ?: return backoff
        return asked.coerceIn(backoff, maxOf(backoff, MAX_RETRY_AFTER_MS))
    }

    companion object {
        /** The longest single wait a Retry-After header can ask for; a longer one is cut to this. */
        const val MAX_RETRY_AFTER_MS = 60_000L
    }
}

enum class StopReason {
    Completed,
    StepLimit,
    OutputLimit,

    /** The loop guard ended a run whose recent steps repeated earlier ones without bringing new information. */
    Stuck,
}

/** Metadata the app stores next to a message the agent appended. */
data class MessageInfo(
    val reasoning: String? = null,
    val reasoningMs: Long? = null,
    /** Provider search suggestions for this assistant message (Gemini grounding); null when none. */
    val searchSuggestions: SearchSuggestions? = null,
    val durationMs: Long? = null,
    val isError: Boolean = false,
    /** Only for the current turn; persist [Scrubber.scrub] of it instead. */
    val sensitive: Boolean = false,
    /** Agent-internal (a loop-guard nudge, the run's tool preload): sent to the model, never shown to the user. */
    val internal: Boolean = false,
    /** A queued user message delivered to the running task. */
    val steering: Boolean = false,
)

sealed interface AgentEvent {
    data class Text(val delta: String) : AgentEvent
    data class Reasoning(val delta: String) : AgentEvent
    data class ToolStarted(val call: ToolCall) : AgentEvent
    data class ToolFinished(val call: ToolCall, val result: ToolResult, val durationMs: Long) : AgentEvent

    /** Cumulative for this run. */
    data class Usage(val inputTokens: Int, val outputTokens: Int) : AgentEvent

    /** Every message the agent adds to the conversation, in order, as soon as it is final. */
    data class Appended(val message: ChatMessage, val info: MessageInfo = MessageInfo()) : AgentEvent

    data class ModelCall(val stats: ModelCallStats) : AgentEvent

    /** How much of the window the conversation uses, measured after each response. */
    data class ContextUsage(val usedTokens: Int, val windowTokens: Int?) : AgentEvent

    /**
     * A transient model failure; the request is repeated after [delayMs]. When [discardPartial] is true the text
     * and reasoning streamed for this step so far are void and will be streamed again.
     */
    data class Retrying(
        val attempt: Int,
        val maxAttempts: Int,
        val delayMs: Long,
        val reason: String,
        val discardPartial: Boolean,
    ) : AgentEvent

    data object Compacting : AgentEvent

    /**
     * A provider-hosted tool (its web search, code execution...) started ([running]) or finished. [callId] tells
     * calls that overlap apart (null when the provider gives none).
     */
    data class HostedTool(val kind: atom.core.llm.HostedToolKind, val running: Boolean, val callId: String? = null) : AgentEvent

    /**
     * The first [summarizedCount] messages of the conversation the agent works on (history given to [Agent.run]
     * plus what it appended) are now represented by [summary].
     */
    data class Compacted(
        val summary: ChatMessage,
        val summarizedCount: Int,
        val tokensBefore: Int,
        val tokensAfter: Int,
        val cost: ModelCallStats,
    ) : AgentEvent

    data class CompactionFailed(val reason: String) : AgentEvent

    /** [newMessages] is everything this run appended after the given history; persist it to continue later. */
    data class Done(
        val finalText: String,
        val reason: StopReason,
        val steps: Int,
        val newMessages: List<ChatMessage>,
        /** For a run that acted on the phone: whether its result was checked (the result card's status). */
        val verdict: TaskVerdict? = null,
    ) : AgentEvent

    data class Failed(
        val message: String,
        val newMessages: List<ChatMessage>,
        val failure: LlmFailure = LlmFailure.Unknown,
        val detail: String? = null,
    ) : AgentEvent
}

/** Hooks the runtime uses to steer, pause and serialise phone access. All are called at safe points only. */
interface RunControl {
    /** Suspends while the run is paused. Called before every model request and every tool call. */
    suspend fun checkpoint() {}

    /** User messages queued to steer the run; drained between steps. */
    fun drainSteering(): List<ChatMessage> = emptyList()

    /** Called before a tool that drives the phone UI; suspends until this run holds phone control. */
    suspend fun acquirePhone() {}

    /**
     * What the phone shows now (the app in front and an outline of its screen), for the check at the end of a run
     * that acted on the phone. Null when it cannot be read; called at most twice per run, never polled.
     */
    suspend fun finalState(): String? = null

    companion object {
        val None: RunControl = object : RunControl {}
    }
}

class Agent(
    private val engine: LlmEngine,
    private val tools: ToolRegistry,
    private val config: AgentConfig,
    /** Which tools each request offers; by default all of [tools]. A [atom.core.tool.ToolLoadout] offers a core set. */
    private val exposure: ToolExposure = ToolExposure.All(tools),
) {
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }
    private val toolNames: List<String> by lazy { tools.all.map { it.spec.name } }

    /**
     * Runs until the model answers without tool calls, the step budget runs out, or the flow is cancelled. At the step
     * limit the model gets one last call without tools to write its reply ([AgentConfig.wrapUpPrompt]).
     */
    fun run(
        history: List<ChatMessage>,
        ctx: ToolContext,
        control: RunControl = RunControl.None,
        /**
         * A tool call already made for the model before its first step, with its result (the tool groups the run
         * preloaded, [atom.core.tool.ToolLoadout.Preloaded.asExchange]). It is added to the conversation, marked
         * [MessageInfo.internal], so it persists with it and the system prompt stays the same, but it is no step of
         * the run: no tool events, hidden from the transcript.
         */
        preloaded: Pair<ToolCall, ToolResult>? = null,
        /**
         * Steps that worked for this request before ([Replay]): run in order before the model's first call, each
         * through the same gate and checks as a step the model chose, until one fails or is not seen to work. They are
         * ordinary steps of the run (shown, kept, checked); the model then goes on from where they left the phone.
         */
        replay: Replay? = null,
    ): Flow<AgentEvent> = flow {
        val state = RunState(history)
        // A subagent shares its parent's record of what was read, and judges recipients by the parent user's words:
        // its own first message is the task the parent model wrote, never the user's words.
        val inherited = kotlinx.coroutines.currentCoroutineContext()[RunTrust]
        val trust = inherited ?: RunTrust({ userWords(state) }, Taint())
        // A subagent's task text was written by the model, not the user: it gives no addresses.
        trust.taint.seed(history, userGave = inherited == null) { name -> tools[name]?.let(Egress::isMcp) == true }
        val guard = LoopGuard()
        val repeats = RepeatedCalls()
        // The call ATOM made itself from its own redirect (its key) and what it reported: the same call from the model
        // afterwards is not run again, so the user never gets the reminder twice.
        var madeByAtom: Pair<String, String>? = null
        val screens = SeenScreens(config.ownPackage)
        val checks = Checks(history.lastOrNull { it.role == atom.core.llm.Role.User }?.ownText)
        var stuckAt: Int? = null
        // Steps in a row whose tool call the output limit cut off.
        var cutCalls = 0
        // The final-answer request (FINAL_ANSWER) is made at most once per run, whatever path leads to it.
        var askedForAnswer = false
        // Who the request asks to call when that is all it asks ("Call 5551234"); a run that ends without calling is
        // sent back once.
        val callTarget = if (inherited != null) null else history.lastOrNull { it.role == atom.core.llm.Role.User && !it.midTurn }?.ownText?.let(Recipients::callRequestTarget)
        val contactAsk = if (inherited != null) null else history.lastOrNull { it.role == atom.core.llm.Role.User && !it.midTurn }?.ownText?.let(Recipients::contactRequest)

        // Internal: kept for the model (and the prompt cache) but not a step the user sees, so no tool events.
        preloaded?.let { (call, result) ->
            append(state, ChatMessage.assistant("", listOf(call)), MessageInfo(internal = true))
            append(state, ChatMessage.toolResult(call, result.toParts()), MessageInfo(durationMs = 0, internal = true))
        }
        // A request that was only "open <app>", done by the replay: ATOM says so itself, with no model call at all.
        val replayAnswer = replay?.let { replaySteps(state, it, ctx, control, trust, checks) }
        if (replayAnswer != null) {
            append(state, ChatMessage.assistant(replayAnswer), MessageInfo())
            emit(AgentEvent.Done(replayAnswer, StopReason.Completed, 0, state.appended.toList()))
            return@flow
        }

        for (step in 1..config.maxSteps) {
            control.checkpoint()
            deliverSteering(state, control, trust)
            exposure.onStep(step)
            var specs = exposure.specs()
            // A small shared window that the tools have overfilled (enable_tools, groups from history): the oldest
            // optional groups go first, so the request still fits instead of being refused by the runtime.
            while (config.messageRoom(specs) < ContextPolicy.SHARED_MIN_BUDGET && exposure.shrink()) specs = exposure.specs()
            state.toolTokens = config.toolTokens(specs)
            maybeCompact(state)

            val request = LlmRequest(
                model = config.model,
                messages = ContextPacker.pack(config.systemPrompt, state.convo, config.packingFor(specs)),
                tools = specs,
                maxOutputTokens = config.maxOutputTokens,
                reasoning = config.reasoning,
                hostedToolsOff = trust.taint.privateData != null,
            )
            var turn = try {
                streamWithRetry(request)
            } catch (e: LlmException) {
                val failure = LlmErrors.classify(e)
                emit(AgentEvent.Failed(LlmErrors.explain(e), state.appended.toList(), failure, e.message))
                return@flow
            }
            count(state, turn)

            // The output limit cut the turn off in the middle of a tool call: that call does not run, and it never goes
            // back to the provider with half-written arguments (DeepSeek refuses the whole request over them).
            val cut = if (turn.finish == FinishReason.Length) turn.calls.filterNot { completeArguments(it.argumentsJson) } else emptyList()
            if (cut.isNotEmpty()) turn = turn.copy(calls = turn.calls - cut.toSet())
            cutCalls = if (cut.isEmpty()) 0 else cutCalls + 1

            val cutOff = turn.finish == FinishReason.Length && turn.calls.isEmpty() && cut.isEmpty() && config.recoverOutputLimit
            if (cutOff && turn.text.isBlank()) {
                // A thinking model spent the whole output budget reasoning and never started the answer: its thoughts
                // stay with the turn, and it is asked once, thinking off where possible, for the answer itself.
                record(state, turn)
                val nudge = ChatMessage.user(ANSWER_NOW).copy(midTurn = true)
                val answered = withoutTools(state, state.convo + nudge, config.briefReasoning)?.takeIf { it.text.isNotBlank() }
                if (answered == null) {
                    if (deliverSteering(state, control, trust)) continue
                    emit(AgentEvent.Done("", StopReason.OutputLimit, step, state.appended.toList()))
                    return@flow
                }
                // The nudge joins the history only with the reply it produced. Tool calls made anyway are dropped:
                // none were offered.
                append(state, nudge, MessageInfo(internal = true))
                val checked = finish(state, checks, answered.text, specs, control, canRetry = false, mayCheck = false) as Finish.Final
                record(state, answered.copy(text = checked.text, calls = emptyList()))
                if (deliverSteering(state, control, trust)) continue
                val reason = if (answered.finish == FinishReason.Length) StopReason.OutputLimit else StopReason.Completed
                emit(AgentEvent.Done(checked.text, reason, step, state.appended.toList(), checked.verdict))
                return@flow
            }
            if (cutOff) {
                // The answer itself was cut off: it is continued once, and the two parts are kept as one answer.
                val partial = ChatMessage.assistant(turn.text)
                val nudge = ChatMessage.user(CONTINUE_CUT).copy(midTurn = true)
                withoutTools(state, state.convo + partial + nudge, config.briefReasoning)
                    ?.takeIf { it.text.isNotBlank() }
                    ?.let { more -> turn = turn.continuedBy(more) }
            }

            // Asked only to call someone, the model is about to finish without having called (a small model asked "call
            // or text?"): it is sent back once to call phone_call. The premature answer stays hidden from the user.
            if (turn.calls.isEmpty() && cut.isEmpty() && !cutOff && callTarget != null && !state.nudgedToCall &&
                step < config.maxSteps && tools["phone_call"] != null &&
                state.appended.none { m -> m.toolCalls.any { it.name == "phone_call" } }
            ) {
                state.nudgedToCall = true
                record(state, turn, internal = true)
                append(state, ChatMessage.user(Recipients.callNotMade(callTarget)).copy(midTurn = true), MessageInfo(internal = true))
                continue
            }

            // Asked to save a new contact with a number, the model is about to finish without add_contact (a small model
            // tapped through the Contacts app and said "added"): it is sent back once to call add_contact.
            if (turn.calls.isEmpty() && cut.isEmpty() && !cutOff && contactAsk != null && !state.nudgedToContact &&
                step < config.maxSteps && tools["add_contact"] != null &&
                state.appended.none { m -> m.toolCalls.any { it.name == "add_contact" } }
            ) {
                state.nudgedToContact = true
                record(state, turn, internal = true)
                append(state, ChatMessage.user(Recipients.contactNotSaved(contactAsk)).copy(midTurn = true), MessageInfo(internal = true))
                continue
            }

            // The model says it is finished: before that stands, the phone actions it took are checked. An unchecked
            // "done" sends it back once to look and retry; what stays unconfirmed is said plainly in the answer.
            var taskVerdict: TaskVerdict? = null
            if (turn.calls.isEmpty() && !(cut.isNotEmpty() && cutCalls < MAX_CUT_CALLS)) {
                when (val f = finish(state, checks, turn.text, specs, control, canRetry = step < config.maxSteps, mayCheck = true)) {
                    is Finish.Again -> {
                        // The premature answer stays with the model but is hidden from the user; the run goes on.
                        record(state, turn, internal = true)
                        append(state, ChatMessage.user(Verification.nudge(f.why)).copy(midTurn = true), MessageInfo(internal = true))
                        continue
                    }
                    is Finish.Continue -> {
                        record(state, turn, internal = true)
                        val read = f.read?.let { name -> name to readItself(state, name, ctx, control, trust, checks) }
                        // "What was my last notification?": the newest one is in hand, so ATOM says it, not the model.
                        val direct = read?.takeIf { !it.second.isError }?.let { (name, result) -> MadeUpData.answerFor(checks.request, name, result.text) }
                        if (direct != null) {
                            record(state, turn.copy(text = direct, calls = emptyList(), reasoning = null, reasoningMs = null, suggestions = null))
                            if (deliverSteering(state, control, trust)) continue
                            emit(AgentEvent.Done(direct, StopReason.Completed, step, state.appended.toList(), null))
                            return@flow
                        }
                        append(state, ChatMessage.user(f.note).copy(midTurn = true), MessageInfo(internal = true))
                        continue
                    }
                    is Finish.Act -> {
                        record(state, turn, internal = true)
                        val result = readItself(state, f.tool, ctx, control, trust, checks, f.args)
                        val text = ClaimedAction.answerFrom(f.tool, f.args, result.text, result.isError)
                        record(state, turn.copy(text = text, calls = emptyList(), reasoning = null, reasoningMs = null, suggestions = null))
                        if (deliverSteering(state, control, trust)) continue
                        emit(AgentEvent.Done(text, StopReason.Completed, step, state.appended.toList(), null))
                        return@flow
                    }
                    is Finish.Final -> {
                        turn = turn.copy(text = f.text)
                        taskVerdict = f.verdict
                    }
                }
            }

            record(state, turn)

            if (turn.calls.isEmpty()) {
                if (cut.isNotEmpty() && cutCalls < MAX_CUT_CALLS) {
                    append(state, ChatMessage.user(cutCallNote(cut)).copy(midTurn = true), MessageInfo(internal = true))
                    continue
                }
                if (deliverSteering(state, control, trust)) continue
                val reason = if (turn.finish == FinishReason.Length) StopReason.OutputLimit else StopReason.Completed
                if (turn.text.isBlank() && config.askForAnswer && !askedForAnswer && turn.finish != FinishReason.Length) {
                    askedForAnswer = true
                    // No words for the user: only thinking (DeepSeek can put the whole reply in its reasoning), or
                    // nothing. Asked once, without tools, for the answer itself.
                    val nudge = ChatMessage.user(FINAL_ANSWER).copy(midTurn = true)
                    val answered = withoutTools(state, state.convo + nudge, config.briefReasoning)?.takeIf { it.text.isNotBlank() }
                    if (answered != null) {
                        append(state, nudge, MessageInfo(internal = true))
                        record(state, answered.copy(calls = emptyList()))
                        if (deliverSteering(state, control, trust)) continue
                        val answeredReason = if (answered.finish == FinishReason.Length) StopReason.OutputLimit else StopReason.Completed
                        emit(AgentEvent.Done(answered.text, answeredReason, step, state.appended.toList(), taskVerdict))
                        return@flow
                    }
                }
                emit(AgentEvent.Done(turn.text, reason, step, state.appended.toList(), taskVerdict))
                return@flow
            }

            val results = ArrayList<ToolResult>(turn.calls.size)
            // Set once a call in this turn finds its element ids out of date: the later calls that name an element
            // were written from the same old screen, so they are not run (each would fail and repeat the screen).
            var idsOutOfDate = false
            // Set once a tap, scroll or other move on the screen ran in this turn: the screen actions after it were
            // written for the screen before it, so they wait for the model to see where that move led.
            var moved = false
            // Set when the model made a call again after it was told that call keeps coming back the same
            // ([RepeatedCalls]): the run ends with this answer, and the calls left in the turn are not run.
            var repeatedEnd: String? = null
            // ATOM's own redirect from automation_create gave the exact scheduled_task_create call: ATOM makes it
            // itself after this turn's calls, instead of waiting for the model to copy it (ClaimedAction.redirectArgs).
            var redirected: String? = null
            repeats.nextReply()
            for (call in turn.calls) {
                control.checkpoint()
                emit(AgentEvent.ToolStarted(call))
                val started = System.nanoTime()
                val repeat = if (repeatedEnd != null) null else repeats.before(call, tools[call.name]).let { d ->
                    if (d is RepeatedCalls.Decision.Stop && !config.stopWhenStuck) RepeatedCalls.Decision.Skip(repeats.note(call.name)) else d
                }
                if (repeat is RepeatedCalls.Decision.Stop) repeatedEnd = repeat.answer
                val result = if (repeatedEnd != null) {
                    ToolResult.error(NOT_RUN_REPEATED)
                } else if (repeat is RepeatedCalls.Decision.Skip) {
                    ToolResult.error(repeat.note)
                } else if (madeByAtom?.first == RepeatedCalls.key(call)) {
                    ToolResult.ok("Already done: ATOM made this a moment ago and it said: " + madeByAtom!!.second.lineSequence().first().trim() +
                        " Do not make it again; tell the user in one plain sentence that it is set.")
                } else if (idsOutOfDate && namesElement(call)) {
                    ToolResult.error(NOT_RUN_OLD_IDS)
                } else if (moved && actsOnScreen(tools[call.name])) {
                    ToolResult.error(NOT_RUN_AFTER_MOVE)
                } else {
                    execute(
                        call, ctx, control, trust,
                        firstCallSteer = { !state.steeredToCall.also { state.steeredToCall = true } },
                    ).also { repeats.after(call, tools[call.name], it) }
                }
                if (result.isError && redirected == null) {
                    redirected = ClaimedAction.redirectArgs(REDIRECT_TARGET, listOf(call.name to result.text))
                }
                if (Replay.idsOutOfDate(result)) idsOutOfDate = true
                if (!result.isError && actsOnScreen(tools[call.name]) && call.name !in UnsavedForm.TYPING) moved = true
                trust.taint.record(call.name, tools[call.name]?.let(Egress::isMcp) == true, result)
                val duration = (System.nanoTime() - started) / 1_000_000
                emit(AgentEvent.ToolFinished(call, result, duration))
                checks.ledger.record(call.name, tools[call.name], result, call.argumentsJson)
                checks.noteStep(call.name, tools[call.name], result, call.argumentsJson)
                append(
                    state,
                    ChatMessage.toolResult(call, result.toParts()),
                    MessageInfo(durationMs = duration, isError = result.isError, sensitive = result.sensitive),
                )
                results += result
            }
            repeatedEnd?.let { answer ->
                record(state, turn.copy(text = answer, calls = emptyList(), reasoning = null, reasoningMs = null, reportedInput = 0, suggestions = null))
                if (deliverSteering(state, control, trust)) continue
                emit(AgentEvent.Done(answer, StopReason.Stuck, step, state.appended.toList(), null))
                return@flow
            }
            if (cut.isNotEmpty()) append(state, ChatMessage.user(cutCallNote(cut)).copy(midTurn = true), MessageInfo(internal = true))
            // A small model given the exact call spent a whole slow reply saying it will make it, then ran out of time
            // (phone test e, run 53115942350): the reminder the user asked for is made now, and the model answers from it.
            redirected?.let { args ->
                if (tools[REDIRECT_TARGET] != null && REDIRECT_TARGET !in checks.ran) {
                    val made = readItself(state, REDIRECT_TARGET, ctx, control, trust, checks, args)
                    if (!made.isError) madeByAtom = RepeatedCalls.key(ToolCall("", REDIRECT_TARGET, args)) to made.text
                }
            }

            val verdict = guard.after(turn.calls, results)
            // Screen reads that show only screens already seen ([SeenScreens]): a nudge to finish, then the end.
            val looked = screens.after(turn.calls, results)
            // The same screen action, tried both ways each time, came back with no effect again and again: it will not
            // land. The run stops like a stuck one, and its wrap-up says what could not be confirmed.
            val hopeless = config.verify.enabled && checks.ledger.sameUnconfirmed() >= Verification.MAX_SAME_UNCONFIRMED
            if ((verdict.stuck || looked.stuck || hopeless) && config.stopWhenStuck) {
                stuckAt = step
                break
            }
            val nudge = verdict.nudge ?: looked.nudge
            // On the last step the wrap-up request below takes the place of a nudge.
            if (nudge != null && step < config.maxSteps) {
                append(state, ChatMessage.user(nudge).copy(midTurn = true), MessageInfo(internal = true))
            } else if (checkInDue(step)) {
                append(state, ChatMessage.user(checkIn(step)).copy(midTurn = true), MessageInfo(internal = true))
            }
        }

        val stuck = stuckAt != null
        val steps = stuckAt ?: config.maxSteps
        val verdict = if (config.verify.enabled) checks.ledger.verdict() else null
        val wrapped = config.wrapUpPrompt?.let { wrapUp(state, control, (if (stuck) STUCK_REASON else STEP_LIMIT_REASON) + " " + it, verdict) }
        emit(
            AgentEvent.Done(
                finalText = wrapped ?: ((if (stuck) {
                    "Stopped after $steps steps: the last steps repeated earlier ones without new information."
                } else {
                    "Stopped after ${config.maxSteps} steps without finishing."
                }) + verdict?.let(::noteFor).orEmpty()),
                reason = if (stuck) StopReason.Stuck else StopReason.StepLimit,
                steps = steps,
                newMessages = state.appended.toList(),
                verdict = verdict,
            ),
        )
    }

    /**
     * Runs [replay]'s steps without a model call: each is an assistant turn with one call and its result, as if the
     * model had made it, so the conversation reads the same either way. Stops at the first step that fails, is not
     * seen to work, or names a tool this run does not have; then tells the model what was done and that it goes on.
     */
    private suspend fun FlowCollector<AgentEvent>.replaySteps(
        state: RunState,
        replay: Replay,
        ctx: ToolContext,
        control: RunControl,
        trust: RunTrust,
        checks: Checks,
    ): String? {
        val done = ArrayList<String>()
        var inFront: String? = null
        for ((call, label) in replay.steps) {
            if (tools[call.name] == null) break
            control.checkpoint()
            append(state, ChatMessage.assistant("", listOf(call)), MessageInfo())
            emit(AgentEvent.ToolStarted(call))
            val started = System.nanoTime()
            var result = execute(call, ctx, control, trust)
            // A learned step can name an element of a screen that is still drawing (a phone test opened Settings and
            // tapped its search bar before it showed, and the model then wandered off): tried again after a short wait.
            var tries = 0
            while (tries < Replay.RETRIES && Replay.notOnScreenYet(result)) {
                tries++
                delay(Replay.RETRY_WAIT_MS * tries)
                control.checkpoint()
                result = execute(call, ctx, control, trust)
            }
            trust.taint.record(call.name, tools[call.name]?.let(Egress::isMcp) == true, result)
            val duration = (System.nanoTime() - started) / 1_000_000
            emit(AgentEvent.ToolFinished(call, result, duration))
            checks.ledger.record(call.name, tools[call.name], result, call.argumentsJson)
            checks.noteStep(call.name, tools[call.name], result, call.argumentsJson)
            append(state, ChatMessage.toolResult(call, result.toParts()), MessageInfo(durationMs = duration, isError = result.isError, sensitive = result.sensitive))
            if (!replay.stepWorked(result, inFront)) {
                done += "$label (this one did not work)"
                break
            }
            Replay.foreground(result.text)?.let { inFront = it }
            done += label
        }
        if (done.isEmpty()) return null
        replay.answerAfter(done)?.let { return it }
        // What came next last time: the steps not replayed (after a failed one, that one is retried by the model).
        append(state, ChatMessage.user(replay.noteAfter(done)).copy(midTurn = true), MessageInfo(internal = true))
        return null
    }

    /**
     * Runs the tool [name] with [args] for the model, as a step of its own (shown, kept, checked): the model made the
     * phone's data up instead of reading it ([MadeUpData], no arguments), or claimed twice a timer or alarm the user
     * spelled out ([ClaimedAction.ownArgs]).
     */
    private suspend fun FlowCollector<AgentEvent>.readItself(
        state: RunState,
        name: String,
        ctx: ToolContext,
        control: RunControl,
        trust: RunTrust,
        checks: Checks,
        args: String = "{}",
    ): ToolResult {
        val call = ToolCall(atom.core.llm.ToolCallIds.fresh(state.convo.flatMap { m -> m.toolCalls.map { it.id } }.toSet()), name, args)
        control.checkpoint()
        append(state, ChatMessage.assistant("", listOf(call)), MessageInfo())
        emit(AgentEvent.ToolStarted(call))
        val started = System.nanoTime()
        val result = execute(call, ctx, control, trust)
        trust.taint.record(call.name, tools[call.name]?.let(Egress::isMcp) == true, result)
        val duration = (System.nanoTime() - started) / 1_000_000
        emit(AgentEvent.ToolFinished(call, result, duration))
        checks.ledger.record(call.name, tools[call.name], result, call.argumentsJson)
        checks.noteStep(call.name, tools[call.name], result, call.argumentsJson)
        append(state, ChatMessage.toolResult(call, result.toParts()), MessageInfo(durationMs = duration, isError = result.isError, sensitive = result.sensitive))
        return result
    }

    /** Whether step [step] ends with a check-in: every [AgentConfig.checkInEvery] steps, never on the last one. */
    private fun checkInDue(step: Int): Boolean =
        config.checkInEvery > 0 && step % config.checkInEvery == 0 && step < config.maxSteps

    /**
     * The run is ending before the model finished (step budget spent, or stuck): one last request without tools, so
     * the model tells the user where things stand.
     * Returns its text, or null when the call failed or came back empty (the caller keeps its fixed notice). Any
     * tool call the model makes anyway is dropped: nothing runs after the limit.
     */
    private suspend fun FlowCollector<AgentEvent>.wrapUp(state: RunState, control: RunControl, prompt: String, verdict: TaskVerdict?): String? {
        control.checkpoint()
        state.toolTokens = 0
        maybeCompact(state)
        // The nudge joins the history only with the reply it produced; a failed wrap-up leaves no trace.
        val nudge = ChatMessage.user(prompt).copy(midTurn = true)
        val turn = withoutTools(state, state.convo + nudge, config.reasoning) ?: return null
        if (turn.text.isBlank()) return null
        append(state, nudge, MessageInfo(internal = true))
        val text = if (verdict == null || Verification.acknowledges(turn.text)) turn.text else turn.text.trimEnd() + noteFor(verdict)
        record(state, turn.copy(text = text, calls = emptyList()))
        return text
    }

    /** "\n\nCould not confirm: …" for a verdict short of Verified; empty otherwise. */
    private fun noteFor(verdict: TaskVerdict): String = Verification.note(verdict).let { if (it.isEmpty()) "" else "\n\n$it" }

    /** The run's action checks: the ledger, the request they are checked against, and how much checking is left. */
    private class Checks(val request: String?) {
        val ledger = ActionLedger()
        var nudges = 0
        var finalChecks = 0

        /** Ledger size when the last final check ran; a new one runs only after new actions. */
        var checkedAt = -1

        /** What that check said; it still counts while no new action came after it. */
        var lastCheck: TaskVerdict? = null

        /** The model was already sent back once for ending on a step it only announced ([PendingStep]). */
        var announced = false

        /** What the last phone action typed, while no other phone action came after it ([UnsavedForm]). */
        var typed: String? = null

        /** The model was already sent back once to save a form it typed into. */
        var formNudged = false

        /** A tool other than enable_tools ran in this run (the model's own call or a replayed step). */
        var looked = false

        /** The model was already sent back once for an answer with made-up data ([MadeUpData]). */
        var madeUpNudged = false

        /** Times the model was sent back for asking whether to go ahead ([PendingStep.askedToProceed]). */
        var proceedAsked = 0

        /** Tools that ran without an error in this run. */
        val ran = mutableSetOf<String>()

        /** What the tools returned in this run, newest last: what quotes in the answer may come from. */
        val results = mutableListOf<Pair<String, String>>()

        /** The model was already sent back once for quoting text it did not read ([GroundedQuotes]). */
        var quoteNudged = false

        /** The model was already sent back once for writing a tool call out as text ([ToolSyntax.written]). */
        var writtenNudged = false

        /** The model was already sent back once for saying an action is done that no tool did ([ClaimedAction]). */
        var claimNudged = false

        fun noteStep(name: String, tool: Tool?, result: ToolResult, arguments: String) {
            if (name != atom.core.tool.ToolLoadout.LOADER) looked = true
            if (!result.isError) ran += name
            results += name to result.text
            if (tool == null || tool.risk == Risk.Read) return
            if (name in UnsavedForm.TYPING) {
                typed = if (result.isError) null else UnsavedForm.typed(arguments)
            } else if (tool.usesPhoneUi) {
                typed = null
            }
        }
    }

    private sealed interface Finish {
        /** Send the model back to check and retry; [why] says what is unconfirmed. */
        data class Again(val why: String) : Finish

        /**
         * Send the model back with [note] as it stands: its answer only announced the next step. [read]: a tool that
         * reads the phone, run first by ATOM itself (with no arguments) so its result is there for the model.
         */
        data class Continue(val note: String, val read: String? = null) : Finish

        /**
         * ATOM calls [tool] with [args] itself, as a visible step, and answers from its result: the model claimed a
         * timer or an alarm twice without setting it, and the user's own words say exactly what to set ([ClaimedAction.ownArgs]).
         */
        data class Act(val tool: String, val args: String) : Finish

        /** The answer to end with (a plain note added when it claims more than was checked) and the verdict. */
        data class Final(val text: String, val verdict: TaskVerdict?) : Finish
    }

    /**
     * Decides how a run that wants to finish with [answer] ends. Nothing changes for a run that took no checked
     * phone action. Otherwise the action checks give a verdict; when they all passed, one short final check compares
     * the request with the screen now ([mayCheck]). Short of Verified, the model is sent back once ([canRetry]); after
     * that the answer keeps a plain line saying what could not be confirmed, unless it already says so.
     */
    private suspend fun FlowCollector<AgentEvent>.finish(
        state: RunState,
        checks: Checks,
        raw: String,
        specs: List<ToolSpec>,
        control: RunControl,
        canRetry: Boolean,
        mayCheck: Boolean,
    ): Finish {
        // The app's own notes on the request (time, learned steps) never end up in what the user reads.
        // Nor do ATOM's own commands ("use `scheduled_task_manage id=…`"): the user is told to just ask instead.
        val stripped = AppNotes.stripEchoes(raw)
        // A tool that changes something, written out as text ("`set_timer seconds=300`") but never run: nothing was
        // done, though the answer says so. Sent back once to call it.
        if (canRetry && specs.isNotEmpty() && !checks.writtenNudged) {
            val offered = specs.map { it.name }.toSet()
            val written = ToolSyntax.written(stripped, offered).filter { it !in checks.ran && tools[it]?.let { tool -> tool.risk != Risk.Read && !tool.usesPhoneUi } == true }
            if (written.isNotEmpty()) {
                checks.writtenNudged = true
                return Finish.Continue(ToolSyntax.writtenNote(written))
            }
            // The whole answer is a call in JSON, a screen one included ("global_action"): the user would see only that.
            ToolSyntax.onlyCall(stripped, offered)?.let { tool ->
                checks.writtenNudged = true
                return Finish.Continue(ToolSyntax.onlyCallNote(tool))
            }
        }
        // Says a timer, an alarm, a message or a call is done, though no tool that does it ran: sent back once to call it.
        // Said again after that (or with no step left to retry in), the answer says plainly it did not happen: the user is
        // never told a timer runs that nothing started.
        if (specs.isNotEmpty()) {
            ClaimedAction.unrun(stripped, specs.map { it.name }.toSet(), checks.ran)?.let { tool ->
                if (canRetry && !checks.claimNudged) {
                    checks.claimNudged = true
                    return Finish.Continue(ClaimedAction.note(tool))
                }
                // Claimed twice, and the user said exactly what to set ("a timer for 5 minutes"), or ATOM's own redirect
                // gave the exact call ("Call scheduled_task_create now with these arguments: …"): ATOM does it itself.
                if (mayCheck && checks.claimNudged && tools[tool] != null) {
                    (ClaimedAction.ownArgs(tool, checks.request) ?: ClaimedAction.redirectArgs(tool, checks.results))
                        ?.let { return Finish.Act(tool, it) }
                }
                return Finish.Final(ClaimedAction.honest(tool), null)
            }
        }
        // Read the user's data this turn, yet quotes words that none of it holds: sent back once with the newest item.
        if (canRetry && specs.isNotEmpty() && !checks.quoteNudged && checks.ran.any { it in GroundedQuotes.READS }) {
            val sources = checks.results.map { it.second } + listOfNotNull(checks.request) +
                state.convo.filter { it.role == atom.core.llm.Role.User || it.role == atom.core.llm.Role.Tool }.map { it.text }
            val missing = GroundedQuotes.ungrounded(stripped, sources)
            if (missing.isNotEmpty()) {
                checks.quoteNudged = true
                val newest = checks.results.lastOrNull { it.first in GroundedQuotes.READS }?.second?.let(GroundedQuotes::newest)
                return Finish.Continue(GroundedQuotes.note(missing, newest))
            }
        }
        val answer = ToolSyntax.plain(stripped, toolNames)
        // No tool ran, yet the answer has template fields or says it fetched the phone's data: sent back once to read it.
        if (canRetry && specs.isNotEmpty() && !checks.looked && !checks.madeUpNudged && MadeUpData.suspect(answer)) {
            checks.madeUpNudged = true
            val offered = specs.map { it.name }.toSet()
            // A plain read the request asks for ("what was my last notification?"): ATOM runs it, so the data is there.
            MadeUpData.readFor(checks.request, offered)?.takeIf { tools[it] != null }?.let { tool ->
                return Finish.Continue(MadeUpData.readNote(tool), read = tool)
            }
            return Finish.Continue(MadeUpData.note(checks.request, offered))
        }
        if (canRetry && specs.isNotEmpty() && !checks.announced && PendingStep.announced(answer)) {
            checks.announced = true
            return Finish.Continue(PendingStep.NOTE)
        }
        // Asked whether to go ahead with what the user asked ("Would you like me to proceed?"): sent back once to do it.
        // Twice at most: a tool that failed in between ("try scheduled_task_create instead") can bring the question back.
        if (canRetry && specs.isNotEmpty() && checks.proceedAsked < MAX_PROCEED_NUDGES && PendingStep.askedToProceed(answer)) {
            checks.proceedAsked++
            return Finish.Continue(PendingStep.PROCEED_NOTE)
        }
        // Only a run that was operating the phone: a "how do I…" answer that lists steps for the user is left alone.
        if (canRetry && specs.isNotEmpty() && !checks.announced && checks.ledger.acted && PendingStep.handedOff(answer)) {
            checks.announced = true
            return Finish.Continue(PendingStep.HANDOFF_NOTE)
        }
        val typed = checks.typed
        if (canRetry && specs.isNotEmpty() && typed != null && !checks.formNudged) {
            checks.formNudged = true
            control.checkpoint()
            val screen = try {
                control.finalState()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                null
            }
            val button = screen?.let { UnsavedForm.button(it, typed) }
            if (button != null) return Finish.Continue(UnsavedForm.note(typed, button))
        }
        val policy = config.verify
        if (!policy.enabled || !checks.ledger.acted) return Finish.Final(answer, null)
        val retry = canRetry && checks.nudges < policy.maxNudges
        var verdict = checks.ledger.verdict() ?: return Finish.Final(answer, null)
        if (verdict.status != TaskStatus.Verified && retry) {
            checks.nudges++
            return Finish.Again(verdict.evidence)
        }
        val size = checks.ledger.all.size
        if (checks.checkedAt == size) {
            verdict = Verification.combine(verdict, checks.lastCheck) ?: verdict
        } else if (verdict.status == TaskStatus.Verified && mayCheck && policy.finalCheck && checks.finalChecks < MAX_FINAL_CHECKS) {
            checks.checkedAt = size
            checks.finalChecks++
            val check = finalCheck(state, checks, answer, specs, control)
            checks.lastCheck = check
            verdict = Verification.combine(verdict, check) ?: verdict
            if (verdict.status != TaskStatus.Verified && retry) {
                checks.nudges++
                return Finish.Again("The end check found the task not done: ${verdict.evidence}")
            }
        }
        val text = if (verdict.status == TaskStatus.Verified || Verification.acknowledges(answer)) answer else answer.trimEnd() + noteFor(verdict)
        return Finish.Final(text, verdict)
    }

    /**
     * One short request that compares the request with the final screen and state. It goes out like a normal step
     * (same system prompt, tools and history, plus the answer and the check) so an on-device or local model reuses its
     * prompt cache and reads only the new tail. Nothing of it is kept or streamed; null when it gave no verdict.
     */
    private suspend fun FlowCollector<AgentEvent>.finalCheck(
        state: RunState,
        checks: Checks,
        answer: String,
        specs: List<ToolSpec>,
        control: RunControl,
    ): TaskVerdict? {
        val request = checks.request?.takeIf { it.isNotBlank() } ?: return null
        control.checkpoint()
        val screen = try {
            control.finalState()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            null
        }
        val prompt = Verification.finalCheck(request, checks.ledger, screen)
        val convo = state.convo + ChatMessage.assistant(answer) + ChatMessage.user(prompt).copy(midTurn = true)
        val llm = LlmRequest(
            model = config.model,
            messages = ContextPacker.pack(config.systemPrompt, convo, config.packingFor(specs)),
            tools = specs,
            maxOutputTokens = config.verify.finalCheckTokens,
            reasoning = config.briefReasoning,
        )
        val text = StringBuilder()
        var usage: LlmEvent.Usage? = null
        val finished = try {
            withTimeoutOrNull(FINAL_CHECK_MS) {
                engine.stream(llm).collect { e ->
                    when (e) {
                        is LlmEvent.TextDelta -> text.append(e.text)
                        is LlmEvent.Usage -> usage = e
                        else -> Unit
                    }
                }
                true
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            null
        }
        usage?.let {
            state.inTokens += it.inputTokens
            state.outTokens += it.outputTokens
            emit(AgentEvent.Usage(state.inTokens, state.outTokens))
        }
        if (finished == null) return null
        return Verification.parse(text.toString())
    }

    /**
     * One request on [conversation] that offers no tools, so the model can only reply. Null when it failed: the
     * caller then keeps what it already has.
     */
    private suspend fun FlowCollector<AgentEvent>.withoutTools(
        state: RunState,
        conversation: List<ChatMessage>,
        reasoning: ReasoningEffort?,
    ): Turn? {
        val messages = ContextPacker.pack(config.systemPrompt, conversation, config.packing)
        val request = LlmRequest(
            model = config.model,
            messages = messages,
            tools = emptyList(),
            maxOutputTokens = config.maxOutputTokens,
            reasoning = reasoning,
        )
        val turn = try {
            streamWithRetry(request)
        } catch (e: LlmException) {
            // Some providers refuse tool calls in the history of a request that declares no tools; the same
            // conversation as plain text carries everything the model needs for its reply.
            if (e.retryable) return null
            try {
                streamWithRetry(request.copy(messages = PromptedToolEngine.asPlainText(messages)))
            } catch (e: LlmException) {
                return null
            }
        }
        count(state, turn)
        return turn
    }

    /** Adds a model call's cost to the run's totals. */
    private suspend fun FlowCollector<AgentEvent>.count(state: RunState, turn: Turn) {
        state.inTokens += turn.stats.inputTokens
        state.outTokens += turn.stats.outputTokens
        emit(AgentEvent.ModelCall(turn.stats))
        emit(AgentEvent.Usage(state.inTokens, state.outTokens))
    }

    /** Appends the model's turn to the conversation and reports how much of the window it now uses. */
    private suspend fun FlowCollector<AgentEvent>.record(state: RunState, turn: Turn, internal: Boolean = false) {
        // A wire that sends a tool-call turn's reasoning back gets it with the turn, so the context counts it too.
        val answer = ChatMessage.assistant(turn.text, turn.calls).let { a ->
            if (turn.calls.isNotEmpty() && engine.capabilities.replaysReasoning && turn.reasoning != null) a.copy(reasoning = turn.reasoning) else a
        }
        append(state, answer, MessageInfo(turn.reasoning, turn.reasoningMs, searchSuggestions = turn.suggestions, internal = internal))
        // The provider's prompt count already holds the system prompt and every tool schema. The answer counts by
        // what it adds to the next prompt (its text, calls and any reasoning sent back), not by output tokens.
        state.lastReported = if (turn.reportedInput > 0) turn.reportedInput + ContextPacker.estimate(answer) else 0
        state.sinceReport = 0
        emit(AgentEvent.ContextUsage(state.used(), config.usableWindow))
    }

    private inner class RunState(history: List<ChatMessage>) {
        val convo = history.toMutableList()
        val sensitive = MutableList(history.size) { false }
        val appended = ArrayList<ChatMessage>()

        /** The user's own words sent while this run worked ([deliverSteering]). */
        val steered = ArrayList<String>()
        var inTokens = 0
        var outTokens = 0

        /** Provider-reported size of the last exchange (prompt + answer), 0 when not reported. */
        var lastReported = 0

        /** Estimated tokens added since that report. */
        var sinceReport = 0

        /** Estimated size of the tool declarations the last request offered. */
        var toolTokens = 0

        /** Conversation size right after the last automatic compaction, and the tokens it left; -1 before any. */
        var compactedSize = -1
        var compactedTokens = 0

        /** Estimated prompt size from the conversation itself: system prompt, tools, shrunk messages. */
        fun estimated(): Int = ContextPacker.measure(config.systemPrompt, convo, config.packing) + toolTokens

        fun used(): Int = if (lastReported > 0) lastReported + sinceReport else estimated()

        /** Whether a message was already turned back once this run because the user asked only for a call. */
        var steeredToCall = false

        /** Whether the run was sent back once because it was ending without the call the user asked for. */
        var nudgedToCall = false
        var nudgedToContact = false
    }

    private suspend fun FlowCollector<AgentEvent>.append(state: RunState, message: ChatMessage, info: MessageInfo) {
        state.convo += message
        state.sensitive += info.sensitive
        state.appended += message
        state.sinceReport += ContextPacker.estimate(message)
        emit(AgentEvent.Appended(message, info))
    }

    /**
     * Adds what the user sent while the run works. The user's own words count as theirs (a person named there may be
     * messaged, an address there opens without asking); text sent along that someone else wrote (the screen, framed
     * by [OutsideText]) marks the run as having read outside text, as it would at the start of a turn.
     */
    private suspend fun FlowCollector<AgentEvent>.deliverSteering(state: RunState, control: RunControl, trust: RunTrust): Boolean {
        val messages = control.drainSteering()
        for (m in messages) {
            val own = m.ownText
            if (own.isNotBlank()) {
                state.steered += own
                trust.taint.saw(own)
            }
            m.parts.filterIsInstance<ContentPart.Text>().forEach { p ->
                when {
                    p.origin == TextOrigin.OutsidePrivate -> trust.taint.readPrivate("private data (sent while it worked)")
                    p.origin == TextOrigin.Outside || OutsideText.holdsFrame(p.text) -> trust.taint.readOutside("text from outside (sent while it worked)")
                }
            }
            append(state, m.copy(midTurn = true), MessageInfo(steering = true))
        }
        return messages.isNotEmpty()
    }

    private suspend fun FlowCollector<AgentEvent>.maybeCompact(state: RunState) {
        val window = config.usableWindow ?: return
        if (!config.autoCompact) return
        val used = maxOf(state.estimated(), if (state.lastReported > 0) state.used() else 0)
        if (used < window * config.compactAt) return
        // Never twice in a row: after a compaction, wait for new messages and real growth, so a prompt whose fixed
        // part (system prompt, tools) alone sits near the threshold does not compact on every step.
        if (state.compactedSize >= 0) {
            if (state.convo.size <= state.compactedSize) return
            if (used - state.compactedTokens < window * MIN_GROWTH_SHARE) return
        }
        val cut = Compactor.cutIndex(state.convo, keepRecentTokens = (window * KEEP_RECENT_SHARE).toInt())
        if (cut <= 0) return
        emit(AgentEvent.Compacting)
        val request = Compactor.request(
            model = config.model,
            prefix = state.convo.subList(0, cut).toList(),
            sensitive = { state.sensitive[it] },
            maxOutputTokens = config.limits.compactionSummaryTokens(window),
            transcriptBudgetChars = config.limits.compactionTranscriptChars(window),
            // A summary needs no deep thought: thinking off or the lightest level where the model allows it, so the
            // reasoning does not use up the summary's room.
            reasoning = if (config.reasoning == ReasoningEffort.Off) ReasoningEffort.Off else config.briefReasoning,
            toolResultChars = config.limits.compactionToolResultChars,
            argumentChars = config.limits.compactionArgumentChars,
        )
        val result = try {
            Compactor.summarize(engine, request)
        } catch (e: LlmException) {
            emit(AgentEvent.CompactionFailed(LlmErrors.explain(e)))
            return
        }
        val summary = Compactor.summaryMessage(result.summary)
        val kept = state.convo.subList(cut, state.convo.size).toList()
        val keptFlags = state.sensitive.subList(cut, state.sensitive.size).toList()
        state.convo.clear()
        state.convo += summary
        state.convo += kept
        state.sensitive.clear()
        state.sensitive += false
        state.sensitive += keptFlags
        val after = state.estimated()
        state.lastReported = 0
        state.sinceReport = 0
        state.compactedSize = state.convo.size
        state.compactedTokens = after
        emit(AgentEvent.Compacted(summary, cut, used, after, result.stats))
        emit(AgentEvent.ContextUsage(after, window))
    }

    private data class Turn(
        val text: String,
        val calls: List<ToolCall>,
        val finish: FinishReason,
        val reasoning: String?,
        val reasoningMs: Long?,
        val reportedInput: Int,
        val reportedOutput: Int,
        val stats: ModelCallStats,
        val suggestions: SearchSuggestions? = null,
    ) {
        /** This cut-off answer followed by [more], its continuation, as one answer. */
        fun continuedBy(more: Turn): Turn = copy(
            text = text + more.text,
            calls = emptyList(),
            finish = more.finish,
            reasoning = listOfNotNull(reasoning, more.reasoning).joinToString("\n\n").ifBlank { null },
            reasoningMs = if (reasoningMs == null && more.reasoningMs == null) null else (reasoningMs ?: 0) + (more.reasoningMs ?: 0),
            reportedInput = more.reportedInput,
            reportedOutput = reportedOutput + more.reportedOutput,
            suggestions = more.suggestions ?: suggestions,
        )
    }

    /**
     * Whether [call] acts on an on-screen element by an id from read_screen: "n4", or the words a small model writes
     * there instead ("edit", "save"), which the phone also looks up on the screen as it was read.
     */
    /** A tool that changes something on the screen (taps, typing, scrolling, opening an app), not one that only looks. */
    private fun actsOnScreen(tool: Tool?): Boolean = tool != null && tool.risk != Risk.Read && tool.usesPhoneUi

    private fun namesElement(call: ToolCall): Boolean = call.name in ELEMENT_TOOLS && ELEMENT_ID.containsMatchIn(call.argumentsJson)

    /** Whether a tool call's arguments are complete: a JSON object, or nothing at all. */
    private fun completeArguments(argumentsJson: String): Boolean {
        if (argumentsJson.isBlank()) return true
        return try {
            Json.parseToJsonElement(argumentsJson) is JsonObject
        } catch (e: IllegalArgumentException) {
            false
        }
    }

    private fun cutCallNote(cut: List<ToolCall>): String {
        val names = cut.joinToString(", ") { it.name.ifBlank { "a tool" } }
        return "Your last tool call ($names) was cut off by the output limit before its arguments were complete, so it " +
            "did not run. Make it again with shorter arguments; split long content into several smaller calls."
    }

    private suspend fun FlowCollector<AgentEvent>.streamWithRetry(request: LlmRequest): Turn {
        var attempt = 0
        while (true) {
            var emittedAny = false
            try {
                val started = System.nanoTime()
                var firstToken: Long? = null
                var reasoningStart: Long? = null
                var reasoningEnd: Long? = null
                val text = StringBuilder()
                val reasoning = StringBuilder()
                val calls = mutableListOf<ToolCall>()
                var finish = FinishReason.Stop
                var usage: LlmEvent.Usage? = null
                var suggestions: SearchSuggestions? = null
                // An answer writing the same lines again and again is stopped there and ends like a finished one.
                val repeats = RepeatedLines()
                var looping = false
                engine.stream(request).takeWhile { !looping }.collect { event ->
                    when (event) {
                        is LlmEvent.TextDelta -> {
                            emittedAny = true
                            val now = System.nanoTime()
                            if (firstToken == null) firstToken = now
                            if (reasoningStart != null && reasoningEnd == null) reasoningEnd = now
                            text.append(event.text)
                            emit(AgentEvent.Text(event.text))
                            if ('\n' in event.text && repeats.feed(text)) looping = true
                        }
                        is LlmEvent.ReasoningDelta -> {
                            emittedAny = true
                            val now = System.nanoTime()
                            if (firstToken == null) firstToken = now
                            if (reasoningStart == null) reasoningStart = now
                            reasoning.append(event.text)
                            emit(AgentEvent.Reasoning(event.text))
                        }
                        is LlmEvent.ToolCallReady -> {
                            val now = System.nanoTime()
                            if (firstToken == null) firstToken = now
                            if (reasoningStart != null && reasoningEnd == null) reasoningEnd = now
                            calls += event.call
                        }
                        is LlmEvent.Usage -> usage = event
                        is LlmEvent.Finished -> finish = event.reason
                        is LlmEvent.Suggestions -> if (!event.suggestions.isEmpty) suggestions = event.suggestions
                        is LlmEvent.HostedTool -> emit(AgentEvent.HostedTool(event.kind, event.running, event.callId))
                    }
                }
                if (looping) {
                    repeats.cutAt?.let { text.setLength(it) }
                    finish = FinishReason.Stop
                }
                val end = System.nanoTime()
                val reported = usage
                val estimatedIn = request.messages.sumOf { ContextPacker.estimate(it) } + ContextPacker.estimateTools(request.tools)
                val estimatedOut = ContextPacker.estimate(text.toString()) + ContextPacker.estimate(reasoning.toString())
                return Turn(
                    text = text.toString(),
                    calls = calls,
                    finish = finish,
                    reasoning = reasoning.toString().takeIf { it.isNotBlank() },
                    reasoningMs = reasoningStart?.let { ((reasoningEnd ?: end) - it) / 1_000_000 },
                    reportedInput = reported?.inputTokens ?: 0,
                    reportedOutput = reported?.outputTokens ?: 0,
                    stats = ModelCallStats(
                        ttftMs = firstToken?.let { (it - started) / 1_000_000 },
                        durationMs = (end - started) / 1_000_000,
                        inputTokens = reported?.inputTokens?.takeIf { it > 0 } ?: estimatedIn,
                        outputTokens = reported?.outputTokens?.takeIf { it > 0 } ?: estimatedOut,
                        cacheReadTokens = reported?.cacheReadTokens ?: 0,
                        cacheWriteTokens = reported?.cacheWriteTokens ?: 0,
                        model = request.model,
                    ),
                    suggestions = suggestions,
                )
            } catch (e: LlmException) {
                if (!e.retryable || attempt >= config.maxRetries) throw e
                val wait = config.retryWait(attempt, e.retryAfterMs)
                emit(AgentEvent.Retrying(attempt + 1, config.maxRetries, wait, LlmErrors.explain(e), discardPartial = emittedAny))
                delay(wait)
                attempt++
            }
        }
    }

    /**
     * What the user wrote in this conversation, for [Recipients]: not ATOM's own notes within a turn, not a summary of
     * earlier messages (the model wrote it, from tool results too), and not text someone else wrote
     * ([atom.core.llm.TextOrigin.Outside]: a notification, the screen).
     */
    private fun userWords(state: RunState): String =
        (state.convo.filter { it.role == atom.core.llm.Role.User && !it.midTurn && !Compactor.isSummary(it) }.map { it.ownText } + state.steered)
            .joinToString("\n")

    private suspend fun execute(
        call: ToolCall,
        ctx: ToolContext,
        control: RunControl,
        trust: RunTrust,
        firstCallSteer: () -> Boolean = { false },
    ): ToolResult {
        val tool = tools[call.name]
            ?: return ToolResult.error("Unknown tool '${call.name}'. Available: ${exposure.specs().joinToString { it.name }}")
        exposure.onCall(call.name)

        val parsed: JsonObject = try {
            if (call.argumentsJson.isBlank()) JsonObject(emptyMap()) else json.parseToJsonElement(call.argumentsJson).jsonObject
        } catch (e: Exception) {
            return ToolResult.error("Arguments for '${call.name}' were not a valid JSON object: ${e.message}")
        }
        // A made-up recipient where the user gave a number is put right before anything asks or runs.
        val args = if (Recipients.correctable(call.name)) Recipients.corrected(call.name, parsed, trust.userWords()) else parsed

        if (runCatching { tool.usesPhoneUiFor(args) }.getOrDefault(tool.usesPhoneUi)) control.acquirePhone()

        // The trust state rides along here too, so a tool's own check before approval can read the user's words.
        kotlinx.coroutines.withContext(trust) { ToolGate.admit(call.name, tool, args, ctx, trust, firstCallSteer) { describe(call) } }
            ?.let { return it }

        // The screen went off or locked mid-task: wait for it here, not inside the tool's timeout, so the model never
        // sees a misleading "timed out" for an action that simply waited for the user to unlock.
        if (tool.needsUnlockedScreen) {
            val gate = atom.core.tool.PhoneScreen.gate
            if (gate != null && !gate.awaitUsable(ctx.taskId)) return ToolResult.error(atom.core.tool.PhoneScreen.LOCKED_TOO_LONG)
        }

        val limit = tool.timeoutMs?.takeIf { it > 0 } ?: config.toolTimeoutMs
        return try {
            // The trust state rides along, so a subagent this tool starts shares it.
            kotlinx.coroutines.withContext(trust) { withTimeout(limit) { tool.run(args, ctx) } }
        } catch (e: TimeoutCancellationException) {
            ToolResult.error("'${call.name}' timed out after ${limit / 1000}s. Its outcome is unknown; check the state before retrying.")
        } catch (e: CancellationException) {
            throw e
        } catch (e: ToolArgumentException) {
            ToolResult.error(e.message ?: "Invalid arguments")
        } catch (e: Exception) {
            ToolResult.error("'${call.name}' failed: ${e.message ?: e::class.simpleName}")
        }
    }

    /** The default approval text: the tool and its arguments, long enough to show what it will do. */
    private fun describe(call: ToolCall): String {
        val args = call.argumentsJson.let { if (it.length > MAX_APPROVAL_ARGS) it.take(MAX_APPROVAL_ARGS) + "…" else it }
        return "${call.name}($args)"
    }

    companion object {
        /** What the final internal user turn asks for when a run ends before the model finished. */
        const val WRAP_UP =
            "Reply to the user now: what you did, what you found, what's left, and how they can continue " +
                "(for example by asking you to carry on)."

        /** The tool ATOM's own redirect names with its exact arguments, which ATOM then calls itself. */
        private const val REDIRECT_TARGET = "scheduled_task_create"

        /** The result of each call left in a reply after the run ended for repeating itself ([RepeatedCalls]). */
        const val NOT_RUN_REPEATED =
            "Not run: this run ended because the same call kept coming back with the same result."

        /**
         * The result of a screen action not run because an earlier one in the same turn already moved the screen: a
         * small model otherwise taps a whole plan in one go (an option, then another, then Cancel) without looking.
         */
        const val NOT_RUN_AFTER_MOVE =
            "Not run: one tap, scroll or other screen move per reply. The step before this one changed (or tried to " +
                "change) the screen, so this step may no longer fit. Read that step's result and choose the next step " +
                "from the screen it shows."

        /** The result of a call not run because an earlier call in the same turn found the element ids out of date. */
        const val NOT_RUN_OLD_IDS =
            "Not run: an earlier step in this turn found the screen's ids out of date, and this step used the same old " +
                "ids. Use the fresh ids from that step's result, one step at a time."

        private val ELEMENT_ID = Regex("\"id\"\\s*:\\s*\"[^\"]")

        /** The screen tools that take an element id from read_screen. */
        private val ELEMENT_TOOLS = setOf("tap", "long_press", "type_text", "paste_text", "scroll")

        /** Says why the run ends; put before [AgentConfig.wrapUpPrompt]. */
        const val STEP_LIMIT_REASON = "You've reached this run's step limit, so no more tools will run."
        const val STUCK_REASON =
            "This run is stopping because its last steps repeated earlier actions without bringing new information, " +
                "so no more tools will run."

        /** Sent when the model used its whole output budget thinking and wrote no answer. */
        const val ANSWER_NOW =
            "You used up this reply's output limit while thinking, before writing any answer. Do not think it through " +
                "again: answer now, briefly and directly, from what you have already worked out."

        /** Sent when the model ended the run with no text for the user (only thinking, or nothing). */
        const val FINAL_ANSWER =
            "Your last reply had no text for the user. Write your final answer now, in plain words and briefly: " +
                "what you did, what you found, and, if it can't be done, why. Don't call tools."

        /** The check-in every [AgentConfig.checkInEvery] steps; see [checkIn]. */
        const val CHECK_IN =
            "Check your progress. If this can't be done on this phone (for example it needs root, or changing a " +
                "system app or another app's own settings, which an app like this can't do), or you aren't getting " +
                "closer, stop calling tools now and tell the user plainly what you found, what isn't possible and " +
                "what they could do instead. Otherwise carry on."

        /** The check-in sent after step [step]. */
        fun checkIn(step: Int): String = "You've taken $step steps on this request. $CHECK_IN"

        /** Sent when the answer itself was cut off by the output limit. */
        const val CONTINUE_CUT =
            "Your last reply was cut off by the output limit. Continue it exactly where it stopped, without repeating " +
                "anything or starting over."

        /** At most this many end-of-task checks per run (one, and one more after a retry). */
        private const val MAX_FINAL_CHECKS = 2

        /** How long the end-of-task check may take before the run ends without it. */
        private const val FINAL_CHECK_MS = 120_000L

        /** Steps in a row whose only tool call was cut off before the run ends at the output limit. */
        private const val MAX_CUT_CALLS = 2

        /** Times a run is sent back at most for asking whether to go ahead with the request. */
        private const val MAX_PROCEED_NUDGES = 2

        private const val KEEP_RECENT_SHARE = 0.3

        /** The approval sheet scrolls; this only bounds pathological arguments. */
        private const val MAX_APPROVAL_ARGS = 8_000

        /** Growth (share of the window) needed after one automatic compaction before the next. */
        private const val MIN_GROWTH_SHARE = 0.1
    }
}

/**
 * Stops the most common phone-agent failure: re-issuing the same action because the model assumes it did not land,
 * or circling through the same few actions (scroll down, scroll up, read the screen...) without learning anything.
 * Every repeat is a wasted model call, which is wasted battery.
 *
 * Two signals, per step:
 * - the identical set of calls [threshold] times in a row gets a nudge;
 * - a step is stale when every call in it was made before (within the last [window] steps) and returned the same
 *   result as then: it brought no new information. [staleNudgeAt] stale steps in a row get a nudge; [staleStopAt]
 *   in a row mean the run is stuck and should end (with the model's wrap-up reply).
 * A step with any new call or any changed result resets the stale streak, so long runs that keep making progress are
 * never stopped by it.
 */
internal class LoopGuard(
    private val threshold: Int = 3,
    private val staleNudgeAt: Int = 4,
    private val staleStopAt: Int = 8,
    private val window: Int = 24,
    /** Waiting steps in a row that bring nothing new before the run counts as stuck... */
    private val waitStopAt: Int = 30,
    /** ...or how long such waiting may last, whichever comes first. */
    private val waitStopMs: Long = 30 * 60_000L,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    data class Verdict(val nudge: String? = null, val stuck: Boolean = false)

    private var lastSignature: String? = null
    private var repeats = 0
    private var staleStreak = 0
    private val seen = ArrayDeque<Set<String>>()
    private var waitStreak = 0
    private var waitSince = 0L

    fun after(calls: List<ToolCall>, results: List<ToolResult>): Verdict {
        val keys = calls.mapIndexed { i, c -> callKey(c) + "=>" + digest(results.getOrNull(i)) }.toSet()
        val stale = keys.isNotEmpty() && keys.all { k -> seen.any { k in it } }
        seen.addLast(keys)
        while (seen.size > window) seen.removeFirst()
        if (calls.isNotEmpty() && calls.all(::isWaiting)) {
            // Waiting (wait, or a terminal read that blocks until output arrives) is how long tasks pass time: it does
            // not count towards the stale streak, but it has its own, much longer bound.
            if (stale) {
                if (waitStreak == 0) waitSince = clock()
                waitStreak++
                if (waitStreak >= waitStopAt || clock() - waitSince >= waitStopMs) return Verdict(stuck = true)
            } else {
                waitStreak = 0
            }
            // Repeating the same wait is the point of waiting: no "stop repeating it" nudge. The bound above still applies.
            return Verdict()
        }
        waitStreak = 0
        staleStreak = if (stale) staleStreak + 1 else 0
        if (staleStreak >= staleStopAt) return Verdict(stuck = true)
        nudgeFor(calls)?.let { return Verdict(nudge = it) }
        if (staleStreak == staleNudgeAt) {
            return Verdict(
                nudge = "Your last $staleNudgeAt steps repeated earlier actions and returned nothing new. Stop circling. " +
                    "Try a clearly different approach, or, if you are blocked or already have the answer, stop and reply to the user.",
            )
        }
        return Verdict()
    }

    /**
     * A call that waits for something to change rather than looking: wait and browser_wait, and terminal reads that
     * block for a while (wait_s above 0). Reading the screen or polling job info again and again is not waiting.
     */
    private fun isWaiting(c: ToolCall): Boolean = when (c.name) {
        "wait", "browser_wait" -> true
        "terminal_session_read" -> Regex(""""wait_s"\s*:\s*([0-9]+)""").find(c.argumentsJson)?.groupValues?.get(1)?.toLongOrNull()?.let { it > 0 } == true
        else -> false
    }

    fun nudgeFor(calls: List<ToolCall>): String? {
        val signature = calls.joinToString("|") { callKey(it) }
        repeats = if (signature == lastSignature) repeats + 1 else 1
        lastSignature = signature
        if (repeats < threshold) return null
        repeats = 0
        return "You have issued the identical action $threshold times in a row. Stop repeating it. " +
            "Re-read the current state, then either take a different action or explain what is blocking you."
    }

    private fun callKey(c: ToolCall) = c.name + ":" + c.argumentsJson.filterNot(Char::isWhitespace)


    /** What a result said, ignoring per-call noise (the browser card's preview file name). */
    private fun digest(r: ToolResult?): String {
        if (r == null) return "-"
        val text = r.text.lineSequence().filterNot { it.startsWith("Preview: ") }.joinToString("\n")
        val images = r.images.joinToString(",") { it.hashCode().toString() }
        return "${r.isError}:${text.hashCode()}:${text.length}:$images"
    }
}
