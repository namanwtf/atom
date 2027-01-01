package atom.desktop

import atom.automation.schedule.MissedRunPolicy
import atom.automation.schedule.Planner
import atom.automation.schedule.QuietHours
import atom.automation.schedule.Schedule
import atom.automation.schedule.ScheduleText
import atom.automation.schedule.problem
import atom.core.llm.ToolSpec
import atom.core.tool.Risk
import atom.core.tool.Tool
import atom.core.tool.ToolContext
import atom.core.tool.ToolResult
import atom.core.tool.optBoolean
import atom.core.tool.optString
import atom.core.tool.schema
import atom.core.tool.string
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.PosixFilePermissions
import java.time.Instant
import java.time.ZoneId
import java.util.UUID

/**
 * A scheduled task or reminder of this computer: ATOM does [prompt] at the times of [schedule], or, for a [reminder],
 * only shows [prompt] then. The schedule words and the times are the phone's (atom.automation.schedule).
 */
@Serializable
data class DesktopTask(
    val id: String,
    val name: String,
    val prompt: String,
    val schedule: Schedule,
    val reminder: Boolean = false,
    val enabled: Boolean = true,
    /** The next time it runs; null when it will not run again (a one-time task that ran). */
    val nextRunAt: Long? = null,
    val lastRunAt: Long? = null,
    /** What the last run gave: the answer, the reminder, or what went wrong. */
    val lastResult: String? = null,
    val lastFailed: Boolean = false,
    val createdAt: Long = 0,
)

/**
 * This computer's scheduled tasks and reminders, kept in ATOM's folder. They run while the app is open; when it was
 * closed (or the computer asleep) at a task's time, the task runs once when ATOM is back if it is less than three
 * hours late, as on the phone, and otherwise waits for its next time.
 *
 * @param run does a task with the AI and returns its answer; throws when it could not.
 * @param remind shows a reminder (and tells about a finished task): title and text.
 */
class DesktopTasks(
    home: File,
    private val scope: CoroutineScope,
    private val run: suspend (DesktopTask) -> String,
    private val remind: (title: String, text: String) -> Unit,
    private val clock: () -> Long = System::currentTimeMillis,
    private val zone: () -> ZoneId = ZoneId::systemDefault,
) {
    private val file = File(home, FILE)
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val serializer = ListSerializer(DesktopTask.serializer())

    private val _tasks = MutableStateFlow(load())
    val tasks: StateFlow<List<DesktopTask>> = _tasks.asStateFlow()

    private val _running = MutableStateFlow<Set<String>>(emptySet())

    /** The ids of the tasks running now. */
    val running: StateFlow<Set<String>> = _running.asStateFlow()

    private var loop: Job? = null

    /** Starts running tasks at their times, until [scope] ends. */
    fun start() {
        if (loop != null) return
        loop = scope.launch {
            while (isActive) {
                tick()
                val now = clock()
                val soonest = _tasks.value.filter { it.enabled }.mapNotNull { it.nextRunAt }.minOrNull()
                delay(((soonest ?: (now + MAX_WAIT_MS)) - now).coerceIn(MIN_WAIT_MS, MAX_WAIT_MS))
            }
        }
    }

    /**
     * Adds a task from plain schedule words ("daily 21:00", "weekdays 8am", "in 30m", "tomorrow 9am"); returns it, or
     * what is wrong with it in plain words.
     */
    fun add(name: String, prompt: String, whenText: String, reminder: Boolean): Result<DesktopTask> {
        val now = clock()
        val schedule = runCatching { ScheduleText.parse(whenText, Instant.ofEpochMilli(now), zone()) }
            .getOrElse { return Result.failure(IllegalArgumentException("ATOM did not understand the time \"$whenText\". Try \"daily 9:00\", \"in 30m\" or \"tomorrow 8am\".")) }
        schedule.problem(Instant.ofEpochMilli(now))?.let { return Result.failure(IllegalArgumentException(it)) }
        val what = prompt.trim().ifEmpty { return Result.failure(IllegalArgumentException("Say what the task should do.")) }
        val task = DesktopTask(
            id = UUID.randomUUID().toString().take(8),
            name = name.trim().ifEmpty { what }.take(MAX_NAME),
            prompt = what.take(MAX_PROMPT),
            schedule = schedule,
            reminder = reminder,
            nextRunAt = next(schedule, now),
            createdAt = now,
        )
        if (_tasks.value.size >= MAX_TASKS) return Result.failure(IllegalArgumentException("This computer has $MAX_TASKS tasks already. Delete one first."))
        change { it + task }
        return Result.success(task)
    }

    /** Pauses or resumes a task; a resumed task runs next at its next time from now. */
    fun setEnabled(id: String, on: Boolean) = change { all ->
        all.map { t -> if (t.id != id) t else t.copy(enabled = on, nextRunAt = if (on) next(t.schedule, clock()) else t.nextRunAt) }
    }

    fun delete(id: String) = change { all -> all.filter { it.id != id } }

    /** Runs a task now, outside its times; null when it started, or why not. */
    fun runNow(id: String): String? {
        val task = _tasks.value.firstOrNull { it.id == id } ?: return "That task is gone."
        if (id in _running.value) return "\"${task.name}\" is running already."
        _running.update { it + task.id }
        scope.launch { perform(task) }
        return null
    }

    fun find(id: String): DesktopTask? = _tasks.value.firstOrNull { it.id == id || it.name.equals(id, ignoreCase = true) }

    /**
     * Starts the tasks whose time has come, each on its own (a long task never holds up a reminder); those that missed
     * their time by too long wait for the next one. Returns the runs started.
     */
    internal fun tick(): List<Job> {
        val now = clock()
        val due = _tasks.value.filter { it.enabled && it.id !in _running.value && (it.nextRunAt ?: Long.MAX_VALUE) <= now }
        val started = mutableListOf<Job>()
        for (task in due) {
            val dueAt = task.nextRunAt ?: continue
            val later = next(task.schedule, now)
            when (Planner.missed(MissedRunPolicy.CatchUp, Instant.ofEpochMilli(dueAt), Instant.ofEpochMilli(now))) {
                Planner.Decision.RunNow -> {
                    update(task.id) { it.copy(nextRunAt = later) }
                    _running.update { it + task.id }
                    started += scope.launch { perform(task) }
                }
                Planner.Decision.Skip -> update(task.id) { it.copy(nextRunAt = later, lastFailed = true, lastResult = MISSED) }
            }
        }
        return started
    }

    /** Runs [task] (already marked running) and keeps what it gave. */
    private suspend fun perform(task: DesktopTask) {
        try {
            val (text, failed) = if (task.reminder) {
                task.prompt to false
            } else {
                runCatching { withTimeoutOrNull(RUN_LIMIT_MS) { run(task) } ?: "It took longer than ${RUN_LIMIT_MS / 60_000} minutes, so ATOM stopped." }
                    .fold({ it.ifBlank { "(no answer)" } to false }, { "It did not work: ${it.message ?: it::class.simpleName}" to true })
            }
            update(task.id) { it.copy(lastRunAt = clock(), lastResult = text.take(MAX_RESULT), lastFailed = failed) }
            runCatching { remind(if (task.reminder) "Reminder" else task.name, if (task.reminder) text else text.take(MAX_SHOWN)) }
        } finally {
            _running.update { it - task.id }
        }
    }

    private fun next(schedule: Schedule, after: Long): Long? =
        Planner.next(schedule, QuietHours(), Instant.ofEpochMilli(after), zone())?.toEpochMilli()

    private fun update(id: String, f: (DesktopTask) -> DesktopTask) = change { all -> all.map { if (it.id == id) f(it) else it } }

    @Synchronized
    private fun change(f: (List<DesktopTask>) -> List<DesktopTask>) {
        val now = f(_tasks.value)
        _tasks.value = now
        save(now)
    }

    private fun load(): List<DesktopTask> = runCatching { json.decodeFromString(serializer, file.readText()) }.getOrDefault(emptyList())

    private fun save(all: List<DesktopTask>) {
        runCatching {
            file.parentFile?.mkdirs()
            val tmp = File(file.parentFile, "$FILE.tmp")
            tmp.writeText("")
            runCatching { Files.setPosixFilePermissions(tmp.toPath(), PosixFilePermissions.fromString("rw-------")) }
            tmp.writeText(json.encodeToString(serializer, all))
            Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        }
    }

    /** The chat's tools for this computer's tasks (never offered to the phone, and not to a task's own run). */
    fun tools(): List<Tool> = listOf(createTool, listTool, manageTool, deleteTool)

    private val createTool = tool(
        "computer_task_create",
        "Make a scheduled task or a reminder on this computer. A reminder (reminder=true) only shows its text at the " +
            "time; a task has ATOM do the prompt at each time and shows the answer. It runs only while ATOM is open on " +
            "this computer. Schedule examples: 'daily 21:00', 'weekdays 07:45', 'weekly mon,thu 09:00', 'every 2h', " +
            "'cron 0 9 * * 1-5'; once: 'in 30m', 'at 18:00' (the next 18:00, local time), 'tomorrow 9am'.",
        Risk.Sensitive,
        schema {
            string("name", "Short name", required = true)
            string("prompt", "For a reminder: what to remind of. For a task: what ATOM should do each time", required = true)
            string("schedule", "When it runs", required = true)
            boolean("reminder", "true for a plain reminder, false for a task ATOM does")
        },
        approval = { a ->
            val reminder = a.optBoolean("reminder") == true
            val whenText = runCatching { ScheduleText.describe(ScheduleText.parse(a.string("schedule"), Instant.ofEpochMilli(clock()), zone()), zone()) }
                .getOrDefault(a.optString("schedule").orEmpty())
            (if (reminder) "Make a reminder on this computer" else "Make a task on this computer") +
                " ($whenText): \"${a.optString("prompt").orEmpty().take(500)}\""
        },
    ) { a, _ ->
        add(a.string("name"), a.string("prompt"), a.string("schedule"), a.optBoolean("reminder") == true).fold(
            { t ->
                ToolResult.ok(
                    "Made \"${t.name}\" (${ScheduleText.describe(t.schedule, zone())}), id ${t.id}. Next: ${nextText(t)}. " +
                        "Tell the user in plain words: it runs while ATOM is open on this computer, and they can pause or " +
                        "delete it under Tasks in the side bar, or just ask you. Never show the id or a tool name.",
                )
            },
            { ToolResult.error(it.message ?: "Not made.") },
        )
    }

    private val listTool = tool(
        "computer_task_list",
        "List this computer's scheduled tasks and reminders with id, schedule, next time and the last result.",
        Risk.Read,
        schema(),
    ) { _, _ ->
        val all = _tasks.value
        if (all.isEmpty()) return@tool ToolResult.ok("No tasks on this computer.")
        ToolResult.ok(all.joinToString("\n") { t ->
            "- ${t.name} [${t.id}] ${if (t.reminder) "reminder" else "task"}, ${ScheduleText.describe(t.schedule, zone())}; " +
                (if (t.enabled) "next ${nextText(t)}" else "paused") + (t.lastResult?.let { "; last: ${it.take(200)}" } ?: "")
        })
    }

    private val manageTool = tool(
        "computer_task_manage",
        "Pause, resume or run now one of this computer's tasks, by id from computer_task_list.",
        Risk.Act,
        schema {
            string("id", "Task id", required = true)
            string("action", "What to do", required = true, enum = listOf("pause", "resume", "run_now"))
        },
    ) { a, _ ->
        val t = find(a.string("id")) ?: return@tool ToolResult.error("No task with id ${a.string("id")}.")
        when (a.string("action")) {
            "pause" -> setEnabled(t.id, false)
            "resume" -> setEnabled(t.id, true)
            "run_now" -> runNow(t.id)?.let { return@tool ToolResult.error(it) }
            else -> return@tool ToolResult.error("Unknown action.")
        }
        ToolResult.ok("Done: ${a.string("action")} \"${t.name}\".")
    }

    private val deleteTool = tool(
        "computer_task_delete",
        "Delete one of this computer's tasks or reminders, by id from computer_task_list.",
        Risk.Sensitive,
        schema { string("id", "Task id", required = true) },
        approval = { a -> "Delete the task \"${find(a.optString("id").orEmpty())?.name ?: a.optString("id").orEmpty()}\" on this computer" },
    ) { a, _ ->
        val t = find(a.string("id")) ?: return@tool ToolResult.error("No task with id ${a.string("id")}.")
        delete(t.id)
        ToolResult.ok("Deleted \"${t.name}\".")
    }

    private fun nextText(t: DesktopTask): String =
        t.nextRunAt?.let { ScheduleText.relative(Instant.ofEpochMilli(it), Instant.ofEpochMilli(clock()), zone()) } ?: "none"

    companion object {
        private const val FILE = "tasks.json"
        const val MAX_TASKS = 100
        private const val MAX_NAME = 60
        private const val MAX_PROMPT = 2_000
        private const val MAX_RESULT = 4_000
        private const val MAX_SHOWN = 240
        const val RUN_LIMIT_MS = 10 * 60_000L
        private const val MIN_WAIT_MS = 1_000L
        private const val MAX_WAIT_MS = 20_000L

        /** Said for a time ATOM missed (closed or asleep for more than three hours past it). */
        const val MISSED = "Skipped: ATOM was not open at the time."
    }
}

/** How a task stands, in a few words: running, paused, when it runs next, or done. */
fun DesktopTask.status(running: Boolean, now: Long, zone: ZoneId = ZoneId.systemDefault()): String = when {
    running -> "Running now…"
    !enabled -> "Paused"
    nextRunAt != null -> "Next: " + ScheduleText.relative(Instant.ofEpochMilli(nextRunAt), Instant.ofEpochMilli(now), zone)
    else -> "Done"
}

/** The schedule in plain words, e.g. "Weekdays at 08:00" or "Once at Tue 18:00". */
fun DesktopTask.whenText(zone: ZoneId = ZoneId.systemDefault()): String = ScheduleText.describe(schedule, zone)

private fun tool(
    name: String,
    description: String,
    risk: Risk,
    parameters: JsonObject,
    approval: (suspend (JsonObject) -> String)? = null,
    body: suspend (JsonObject, ToolContext) -> ToolResult,
): Tool = object : Tool {
    override val spec = ToolSpec(name, description, parameters)
    override val risk = risk
    override suspend fun approvalText(args: JsonObject): String? = approval?.let { f -> runCatching { f(args) }.getOrNull() }
    override suspend fun run(args: JsonObject, ctx: ToolContext) = body(args, ctx)
}
