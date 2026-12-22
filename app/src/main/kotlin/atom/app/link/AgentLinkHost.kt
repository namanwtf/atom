package atom.app.link

import android.content.Context
import android.util.Log
import atom.app.graph
import atom.core.agent.ToolGate
import atom.core.io.AtRest
import atom.core.tool.ApprovalRequest
import atom.core.tool.Tool
import atom.core.tool.ToolContext
import atom.core.tool.ToolResult
import atom.ui.feature.RunSource
import atom.ui.feature.TurnContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import java.io.File
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap

/**
 * The Android side of [AgentLink]: keeps preparations and started tasks (sealed at rest, 48 hours for a draft), makes a
 * draft with one model call (the same one `ai.generate` uses, no tools), starts a task in ATOM's task runner when the
 * person answered a nudge, and makes every send, call or booking in such a task ask the person first, except the exact
 * text they already approved.
 */
internal object AgentLinkHost {
    private const val TAG = "AtomLinkWork"
    private const val FILE = "atom4_link_work.json"
    private const val BUSY_TRIES = 6
    private const val BUSY_WAIT_MS = 5_000L
    private const val WATCH_MS = 3 * 3_600_000L

    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val lock = Any()
    private val random = SecureRandom()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** Tasks started for an app and still known in this process, by conversation id: the text the person approved, if any. */
    private val running = ConcurrentHashMap<String, Approved>()

    private class Approved(val approval: AgentLink.Approval?, val signal: JsonObject?, val workId: String, val at: Long = System.currentTimeMillis())

    /** One `agent.act` at a time, so two copies of the same request cannot both start a task. */
    private val actLock = Mutex()

    @Volatile
    private var app: Context? = null

    /** Once, at app start: the rule that makes sends in these tasks ask first. */
    fun install(context: Context) {
        if (app != null) return
        app = context.applicationContext
        ToolGate.policies += { tool, args, ctx -> policy(tool, args, ctx) }
    }

    /** True for a conversation a task from another app of the suite runs in. */
    fun isLinkRun(conversationId: String): Boolean = running.containsKey(conversationId)

    /** The `agent.act` id a conversation's task came from, for the session note written back to Engram; null otherwise. */
    fun workIdOf(conversationId: String): String? = running[conversationId]?.workId

    fun worker(context: Context, caller: String, backend: CosmosAi.Backend): CosmosAi.Agent = Worker(context.applicationContext, caller, backend)

    private class Worker(private val app: Context, private val caller: String, private val backend: CosmosAi.Backend) : CosmosAi.Agent {
        override suspend fun prepare(p: AgentLink.Prepare): String {
            if (!LinkServing.mayPrepare(kotlinx.coroutines.currentCoroutineContext())) throw CosmosAi.notAllowed()
            val now = System.currentTimeMillis()
            var made: AgentLink.Prepared? = null
            var reused: String? = null
            update(app) { s ->
                // The same nudge asked again while its preparation is kept gets the same one back.
                s.prepared.lastOrNull { it.caller == caller && it.workId == p.work.id && now < it.expiresAt && it.status != AgentLink.FAILED }
                    ?.let { reused = it.id; return@update s }
                val times = s.prepareTimes[caller].orEmpty()
                if (!AgentLink.underLimit(times, now, AgentLink.PREPARE_PER_HOUR)) throw CosmosAi.rateLimited(AgentLink.retryAfterMs(times, now))
                val entry = AgentLink.Prepared(
                    id = "p-" + token(), caller = caller, workId = p.work.id, kind = p.work.kind, title = p.work.title,
                    status = AgentLink.PENDING, createdAt = now, expiresAt = now + AgentLink.PREPARED_TTL_MS,
                )
                made = entry
                s.copy(prepared = s.prepared + entry, prepareTimes = s.prepareTimes + (caller to AgentLink.counted(times, now)))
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
                deadlineMs = CosmosAi.MAX_DEADLINE_MS,
            )
            var tries = 0
            var result: AgentLink.Prepared? = null
            while (result == null) {
                result = try {
                    val answer = backend.generate(ask, CosmosAi.system(ask), CosmosAi.user(ask))
                    if (ask.onDeviceOnly && !answer.onDevice) throw CosmosAi.cloudRefused()
                    val (summary, draft) = AgentLink.parsePrepared(CosmosAi.clean(answer.text, ask.maxChars))
                    if (draft == null) entry.copy(status = AgentLink.FAILED, reason = "The model gave no draft.")
                    else entry.copy(status = AgentLink.READY, summary = summary, draft = draft)
                } catch (r: CosmosAi.Refused) {
                    // ATOM answers one request at a time: a preparation waits its turn instead of failing.
                    if (r.name == "busy" && ++tries < BUSY_TRIES) {
                        delay(BUSY_WAIT_MS)
                        null
                    } else {
                        entry.copy(status = AgentLink.FAILED, reason = r.message)
                    }
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: Exception) {
                    entry.copy(status = AgentLink.FAILED, reason = "The preparation failed.")
                }
            }
            val done = result ?: return
            update(app) { s -> s.copy(prepared = s.prepared.map { if (it.id == done.id) done else it }) }
        }

        override suspend fun prepared(id: String): AgentLink.View {
            val now = System.currentTimeMillis()
            return AgentLink.view(load(app).prepared.firstOrNull { it.id == id && it.caller == caller }, now)
        }

        override suspend fun act(a: AgentLink.Act): Pair<String, String?> = actLock.withLock { start(a) }

        private suspend fun start(a: AgentLink.Act): Pair<String, String?> {
            val now = System.currentTimeMillis()
            val state = load(app)
            // The act's id is an idempotency key: the same id again gets the task already started, never a second one.
            AgentLink.startedFor(state, caller, a.work.id)?.let { task ->
                return AgentLink.actStatus(status(task.taskId).first) to task.taskId
            }
            val times = state.actTimes[caller].orEmpty()
            if (!AgentLink.underLimit(times, now, AgentLink.ACT_PER_HOUR)) throw CosmosAi.rateLimited(AgentLink.retryAfterMs(times, now))
            val prepared = a.preparedId?.let { id -> state.prepared.firstOrNull { it.id == id } }
            val draft = AgentLink.draftFor(a, prepared, caller, now)
            val approval = AgentLink.approval(a, draft)
            val prompt = AgentLink.actPrompt(a, draft)
            val context = TurnContext(
                text = AgentLink.actContext(a, draft), imageJpeg = null, note = "From Engram: ${a.work.title.take(80)}", source = "Engram",
            )
            val tasks = app.graph.tasks
            // Registered before the run starts, so its very first step already follows the rule.
            val conversationId = atom.app.data.Conversation.newId()
            forgetFinished(tasks)
            running[conversationId] = Approved(approval, a.work.signal, a.work.id)
            val started = tasks.start(prompt, conversationId, RunSource.Chat, emptyList(), capabilities = null, context = context)
            if (started == null) {
                running.remove(conversationId)
                return AgentLink.FAILED to null
            }
            val taskId = "t-" + token()
            val task = AgentLink.Task(
                taskId = taskId, caller = caller, conversationId = started, workId = a.work.id, title = a.work.title,
                status = AgentLink.RUNNING, message = "ATOM is working on it.", draft = approval?.text, startedAt = now,
            )
            update(app) { s -> s.copy(tasks = s.tasks + task, actTimes = s.actTimes + (caller to AgentLink.counted(times, now))) }
            scope.launch { watch(app, task) }
            return AgentLink.STARTED to taskId
        }

        override suspend fun status(taskId: String): Pair<String, String> {
            val task = load(app).tasks.firstOrNull { it.taskId == taskId && it.caller == caller }
                ?: return AgentLink.UNKNOWN to "No such task from this app."
            val run = app.graph.tasks.liveRuns.value[task.conversationId]
            return if (run != null) {
                AgentLink.statusOf(run.active, run.pending != null, run.outcome?.name, run.finalText, run.error)
            } else {
                task.status to task.message
            }
        }
    }

    /** Follows a started task to its end and keeps how it ended; a task that failed is written back to Engram too. */
    private suspend fun watch(app: Context, task: AgentLink.Task) {
        val tasks = app.graph.tasks
        val end = withTimeoutOrNull(WATCH_MS) {
            tasks.liveRuns.first { runs -> runs[task.conversationId]?.let { !it.active && it.outcome != null } == true }[task.conversationId]
        }
        val (status, message) = if (end == null) {
            AgentLink.UNKNOWN to "ATOM lost track of this task."
        } else {
            AgentLink.statusOf(false, false, end.outcome?.name, end.finalText, end.error)
        }
        update(app) { s ->
            s.copy(tasks = s.tasks.map { if (it.taskId == task.taskId) it.copy(status = status, message = message, endedAt = System.currentTimeMillis()) else it })
        }
        // Finished and step-limit runs are written back by the task runner itself; the others are written here.
        if (end?.outcome?.name !in setOf("Completed", "StepLimit")) {
            EngramContext.recordSession(
                app,
                EngramMemory.Session("From Engram: ${task.title}", "$status: $message", emptyList(), emptyList(), System.currentTimeMillis(), task.workId),
            )
        }
    }

    /** Keeps the list of these tasks short: tasks that ended are dropped once there are more than a few. */
    private fun forgetFinished(tasks: atom.app.agent.TaskRunner) {
        if (running.size < KEPT_RUNS) return
        val live = tasks.liveRuns.value
        val now = System.currentTimeMillis()
        running.entries.filter { (id, a) -> now - a.at > 10 * 60_000L && live[id]?.active != true }.forEach { running.remove(it.key) }
    }

    private const val KEPT_RUNS = 32

    /** The rule [install] adds to every tool call: in a task started for an app, sends, calls and bookings ask first. */
    private suspend fun policy(tool: Tool, args: JsonObject, ctx: ToolContext): ToolResult? {
        if (running.isEmpty()) return null
        val context = app ?: return null
        val conversation = runCatching { context.graph.tasks.conversationOf(ctx.taskId) }.getOrNull() ?: return null
        val approved = running[conversation] ?: return null
        val name = tool.spec.name
        val question = AgentLink.mustAsk(name, args, approved.approval)
            ?: AgentLink.linkQuestion(name, args, approved.signal)
            ?: if (atom.device.screen.SendTaps.sends(name, args)) "Send what is on the screen ($name)" else null
        question ?: return null
        return if (ctx.approve(ApprovalRequest(question, reason = AgentLink.ASK_REASON, alwaysAsk = true))) null
        else ToolResult.error(ToolGate.DECLINED)
    }

    private fun token(): String = ByteArray(12).also(random::nextBytes).joinToString("") { "%02x".format(it) }

    private fun file(context: Context) = File(context.filesDir, FILE)

    private fun load(context: Context): AgentLink.State = synchronized(lock) { read(context) }

    private fun read(context: Context): AgentLink.State {
        val text = try {
            AtRest.readTextOrNull(file(context)) ?: return AgentLink.State()
        } catch (e: AtRest.KeyUnavailable) {
            return AgentLink.State()
        } catch (e: AtRest.Unreadable) {
            AtRest.setAside(file(context))
            return AgentLink.State()
        } catch (e: Exception) {
            return AgentLink.State()
        }
        return runCatching { json.decodeFromString(AgentLink.State.serializer(), text) }.getOrDefault(AgentLink.State())
    }

    /** Reads, changes and writes the kept state under one lock; [change] may throw to refuse (nothing is written). */
    private fun update(context: Context, change: (AgentLink.State) -> AgentLink.State) {
        synchronized(lock) {
            val now = System.currentTimeMillis()
            val before = AgentLink.prune(read(context), now)
            val after = change(before)
            runCatching { AtRest.writeTextAtomic(file(context), json.encodeToString(AgentLink.State.serializer(), after)) }
                .onFailure { Log.w(TAG, "could not keep the link work: ${it.javaClass.simpleName}") }
        }
    }
}
