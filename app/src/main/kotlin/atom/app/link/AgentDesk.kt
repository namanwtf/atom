package atom.app.link

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * The worker calls for one asking app, in plain Kotlin: what is kept ([Store]), the one model call that prepares, and
 * the task started when the person answered a nudge ([Runs], ATOM's task runner on the phone). [AgentLinkHost] gives
 * it the phone's parts; the unit tests give it a scripted model and fake tools, so each kind of work is tested end to
 * end through the same code.
 */
internal class AgentDesk(
    private val caller: String,
    private val store: Store,
    private val runs: Runs,
    private val backend: CosmosAi.Backend,
    private val scope: CoroutineScope,
    /** One `agent.act` at a time across every call, so two copies of the same request cannot both start a task. */
    private val actLock: Mutex,
    private val token: () -> String,
    private val now: () -> Long = System::currentTimeMillis,
    private val busyWaitMs: Long = BUSY_WAIT_MS,
) : CosmosAi.Agent {
    /** Where preparations and tasks are kept (sealed at rest on the phone). */
    interface Store {
        fun load(): AgentLink.State

        /** Reads, changes and writes under one lock; [change] may throw to refuse (nothing is written). */
        fun update(change: (AgentLink.State) -> AgentLink.State)
    }

    /** What a task started for an app needs from ATOM's task runner. */
    interface Runs {
        /** Starts [job] with its rule already in place for its first step; the conversation id, or null. */
        suspend fun start(job: Job): String?

        /** How the run in [conversationId] stands now, or null when the runner no longer knows it. */
        fun live(conversationId: String): Live?

        /** Called once [task] is kept, to follow it to its end. */
        fun follow(task: AgentLink.Task)
    }

    /** A task to start: ATOM's own request, Engram's data beside it, the note shown with it, and its rule. */
    data class Job(val prompt: String, val context: String, val note: String, val gate: LinkGate)

    /** A run as the task runner shows it, with what the person said to its questions. */
    data class Live(
        val active: Boolean,
        val question: String?,
        val outcome: String?,
        val finalText: String?,
        val error: String?,
        val declined: String? = null,
        val changed: Int = 0,
        /** The person approved a message in Engram and it never went to the send tool. */
        val unsent: Boolean = false,
    ) {
        fun status(): Pair<String, String> =
            AgentLink.statusOf(active, question != null, outcome, finalText, error, question, declined, changed, unsent)
    }

    override suspend fun prepare(p: AgentLink.Prepare): String {
        if (!LinkServing.mayPrepare(currentCoroutineContext())) throw CosmosAi.notAllowed()
        // Work that must stay on the phone, with no on-device model here, is refused at once with cloud_refused (as
        // ai.generate is), so the asking app can offer the person the choice instead of a preparation that fails.
        if (!p.allowCloud && backend.models().none { it.onDevice }) throw CosmosAi.cloudRefused()
        val t = now()
        var made: AgentLink.Prepared? = null
        var reused: String? = null
        store.update { s ->
            // The same nudge asked again while its preparation is kept (pending or ready) gets the same one back; one
            // that failed or was cut short is made again.
            val kept = s.prepared.lastOrNull { it.caller == caller && it.workId == p.work.id }
                ?.takeIf { AgentLink.view(it, t).status == AgentLink.PENDING || AgentLink.view(it, t).status == AgentLink.READY }
            if (kept != null) {
                reused = kept.id
                s
            } else {
                val times = s.prepareTimes[caller].orEmpty()
                if (!AgentLink.underLimit(times, t, AgentLink.PREPARE_PER_HOUR)) throw CosmosAi.rateLimited(AgentLink.retryAfterMs(times, t))
                val entry = AgentLink.Prepared(
                    id = "p-" + token(), caller = caller, workId = p.work.id, kind = p.work.kind, title = p.work.title,
                    status = AgentLink.PENDING, createdAt = t, expiresAt = t + AgentLink.PREPARED_TTL_MS,
                    action = AgentLink.actionOf(p.work),
                )
                made = entry
                s.copy(prepared = s.prepared + entry, prepareTimes = s.prepareTimes + (caller to AgentLink.counted(times, t)))
            }
        }
        reused?.let { return it }
        val entry = made ?: throw CosmosAi.busy()
        scope.launch(LinkServing(caller, preparing = true)) { make(entry, p) }
        return entry.id
    }

    private suspend fun make(entry: AgentLink.Prepared, p: AgentLink.Prepare) {
        val ask = CosmosAi.Ask(
            task = "draft_reply",
            instructions = AgentLink.prepareInstructions(p.work),
            question = null,
            data = AgentLink.prepareData(p.work),
            onDeviceOnly = !p.allowCloud,
            maxChars = AgentLink.PREPARE_OUTPUT_CHARS,
            deadlineMs = AgentLink.PREPARE_DEADLINE_MS,
        )
        var tries = 0
        var result: AgentLink.Prepared? = null
        while (result == null) {
            result = try {
                val answer = backend.generate(ask, CosmosAi.system(ask), CosmosAi.user(ask))
                if (ask.onDeviceOnly && !answer.onDevice) throw CosmosAi.cloudRefused()
                val (summary, draft) = AgentLink.parsePrepared(CosmosAi.clean(answer.text, ask.maxChars))
                if (draft == null) entry.copy(status = AgentLink.FAILED, reason = "The model gave no draft. Ask again later.")
                else entry.copy(status = AgentLink.READY, summary = summary, draft = draft)
            } catch (r: CosmosAi.Refused) {
                // ATOM answers one request at a time: a preparation waits its turn instead of failing.
                if (r.name == "busy" && ++tries < BUSY_TRIES) {
                    delay(busyWaitMs)
                    null
                } else {
                    entry.copy(status = AgentLink.FAILED, reason = r.message)
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                entry.copy(status = AgentLink.FAILED, reason = "The preparation failed. Ask again later.")
            }
        }
        val done = result ?: return
        store.update { s -> s.copy(prepared = s.prepared.map { if (it.id == done.id) done else it }) }
    }

    override suspend fun prepared(id: String): AgentLink.View =
        AgentLink.view(store.load().prepared.firstOrNull { it.id == id && it.caller == caller }, now())

    override suspend fun act(a: AgentLink.Act): AgentLink.Acted = actLock.withLock { start(a) }

    private suspend fun start(a: AgentLink.Act): AgentLink.Acted {
        val t = now()
        val state = store.load()
        // The act's id is an idempotency key: the same id again gets the task already started, never a second one,
        // and always answers `started` with that task (Engram's step-6 spec, 5.3); its state is in the message.
        AgentLink.startedFor(state, caller, a.work.id)?.let { task ->
            val now = status(task.taskId)
            return AgentLink.Acted(AgentLink.STARTED, task.taskId, AgentLink.againMessage(now.status, now.message), now.retryAt)
        }
        // Blocked until a window opens (check-in): nothing starts, and `retryAt` says when to ask again.
        AgentLink.notNow(a.work, t)?.let { return AgentLink.Acted(AgentLink.FAILED, null, it.message, it.retryAt) }
        val prepared = a.preparedId?.let { id -> state.prepared.firstOrNull { it.id == id && it.caller == caller } }
        // A confirmed act goes to exactly one person: never the first of several, never all of them (spec 5.3). Like an
        // early check-in, this does not use up the nudge id.
        if (a.confirmed && AgentLink.onePerson(a.work.signal) == null) {
            return AgentLink.Acted(AgentLink.FAILED, null, AgentLink.NO_SINGLE_PERSON)
        }
        val times = state.actTimes[caller].orEmpty()
        if (!AgentLink.underLimit(times, t, AgentLink.ACT_PER_HOUR)) throw CosmosAi.rateLimited(AgentLink.retryAfterMs(times, t))
        val draft = AgentLink.draftFor(a, prepared, caller, t)
        val approval = AgentLink.approval(a, draft, prepared)
        val job = Job(
            prompt = AgentLink.actPrompt(a, draft, prepared),
            context = AgentLink.actContext(a, draft, prepared),
            note = "From Engram: ${a.work.title.take(80)}",
            gate = LinkGate(approval, a.work.signal, a.work.id, t),
        )
        val conversationId = runs.start(job) ?: return AgentLink.Acted(AgentLink.FAILED, null, AgentLink.COULD_NOT_START)
        val task = AgentLink.Task(
            taskId = "t-" + token(), caller = caller, conversationId = conversationId, workId = a.work.id, title = a.work.title,
            status = AgentLink.RUNNING, message = "ATOM is working on it.", draft = approval?.text, startedAt = t,
            retryAt = AgentLink.opensAt(a.work)?.takeIf { it > t },
        )
        store.update { s -> s.copy(tasks = s.tasks + task, actTimes = s.actTimes + (caller to AgentLink.counted(times, t))) }
        runs.follow(task)
        val draftView = if (a.draft == null && a.preparedId != null) AgentLink.view(prepared, t).status else null
        return AgentLink.Acted(AgentLink.STARTED, task.taskId, AgentLink.startedMessage(a, approval, draftView, prepared))
    }

    override suspend fun status(taskId: String): AgentLink.Stated {
        val task = store.load().tasks.firstOrNull { it.taskId == taskId && it.caller == caller }
            ?: return AgentLink.Stated(AgentLink.UNKNOWN, AgentLink.NO_TASK)
        val (status, message) = runs.live(task.conversationId)?.status() ?: (task.status to task.message)
        // A check-in started just before its window opened and stopped short: `retryAt` says when it opens.
        val retryAt = task.retryAt?.takeIf { status == AgentLink.FAILED && it > now() }
        return AgentLink.Stated(status, message, retryAt)
    }

    companion object {
        const val BUSY_TRIES = 6
        const val BUSY_WAIT_MS = 5_000L
    }
}
