package atom.app.link

import android.content.Context
import android.util.Log
import atom.app.graph
import atom.core.agent.ToolGate
import atom.core.io.AtRest
import atom.core.tool.Tool
import atom.core.tool.ToolContext
import atom.core.tool.ToolResult
import atom.ui.feature.RunSource
import atom.ui.feature.TurnContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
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
    private const val WATCH_MS = 3 * 3_600_000L

    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val lock = Any()
    private val random = SecureRandom()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** Tasks started for an app and still known in this process, by conversation id: each one's rule ([LinkGate]). */
    private val running = ConcurrentHashMap<String, LinkGate>()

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

    fun worker(context: Context, caller: String, backend: CosmosAi.Backend): CosmosAi.Agent {
        val app = context.applicationContext
        return AgentDesk(caller, FileStore(app), PhoneRuns(app), backend, scope, actLock, ::token)
    }

    /** The kept state, sealed at rest in ATOM's own files. */
    private class FileStore(private val app: Context) : AgentDesk.Store {
        override fun load(): AgentLink.State = AgentLinkHost.load(app)
        override fun update(change: (AgentLink.State) -> AgentLink.State) = AgentLinkHost.update(app, change)
    }

    /** ATOM's task runner: the task appears in the chat list and runs in the background. */
    private class PhoneRuns(private val app: Context) : AgentDesk.Runs {
        override suspend fun start(job: AgentDesk.Job): String? {
            val tasks = app.graph.tasks
            // Registered before the run starts, so its very first step already follows the rule.
            val conversationId = atom.app.data.Conversation.newId()
            forgetFinished(tasks)
            running[conversationId] = job.gate
            val context = TurnContext(text = job.context, imageJpeg = null, note = job.note, source = "Engram")
            val started = tasks.start(job.prompt, conversationId, RunSource.Chat, emptyList(), capabilities = null, context = context)
            if (started == null) {
                running.remove(conversationId)
                return null
            }
            if (started != conversationId) running[started] = job.gate
            return started
        }

        override fun live(conversationId: String): AgentDesk.Live? {
            val run = app.graph.tasks.liveRuns.value[conversationId] ?: return null
            val gate = running[conversationId]
            return AgentDesk.Live(run.active, run.pending?.action, run.outcome?.name, run.finalText, run.error, gate?.declined, gate?.changed ?: 0, unsent(gate))
        }

        override fun follow(task: AgentLink.Task) {
            scope.launch { watch(app, task) }
        }
    }

    /** Follows a started task to its end and keeps how it ended; a task that failed is written back to Engram too. */
    private suspend fun watch(app: Context, task: AgentLink.Task) {
        val tasks = app.graph.tasks
        val end = withTimeoutOrNull(WATCH_MS) {
            tasks.liveRuns.first { runs -> runs[task.conversationId]?.let { !it.active && it.outcome != null } == true }[task.conversationId]
        }
        val gate = running[task.conversationId]
        val (status, message) = if (end == null) {
            AgentLink.UNKNOWN to AgentLink.LOST
        } else {
            AgentDesk.Live(false, null, end.outcome?.name, end.finalText, end.error, gate?.declined, gate?.changed ?: 0, unsent(gate)).status()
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

    private fun unsent(gate: LinkGate?): Boolean = gate != null && gate.approval != null && !gate.approvedSent

    /**
     * The first step of a task's run, made by ATOM itself before the model's first call: the message the person
     * approved in Engram, sent word for word to that person ([LinkGate.firstSend]). Null for every other run.
     */
    fun firstStep(conversationId: String, taken: Set<String>): atom.core.agent.Replay? = running[conversationId]?.firstSend(taken)

    /** Keeps the list of these tasks short: tasks that ended are dropped once there are more than a few. */
    private fun forgetFinished(tasks: atom.app.agent.TaskRunner) {
        if (running.size < KEPT_RUNS) return
        val live = tasks.liveRuns.value
        val now = System.currentTimeMillis()
        running.entries.filter { (id, a) -> now - a.at > 10 * 60_000L && live[id]?.active != true }.forEach { running.remove(it.key) }
    }

    private const val KEPT_RUNS = 32

    /** The rule [install] adds to every tool call: in a task started for an app, sends, calls, deletions and bookings ask first. */
    private suspend fun policy(tool: Tool, args: JsonObject, ctx: ToolContext): ToolResult? {
        if (running.isEmpty()) return null
        val context = app ?: return null
        val conversation = runCatching { context.graph.tasks.conversationOf(ctx.taskId) }.getOrNull() ?: return null
        val gate = running[conversation] ?: return null
        return gate.check(tool, args, ctx, atom.device.screen.SendTaps.sends(tool.spec.name, args))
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
