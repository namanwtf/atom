package atom.automation

import atom.automation.rule.Action
import atom.automation.rule.BatteryEstimator
import atom.automation.rule.CompileResult
import atom.automation.rule.ConflictDetector
import atom.automation.rule.Rule
import atom.automation.rule.Trigger
import atom.automation.rule.Triggers
import atom.automation.rule.describe
import atom.automation.schedule.Planner
import atom.automation.schedule.QuietHours
import atom.automation.schedule.ScheduleText
import atom.automation.schedule.problem
import atom.automation.system.AutomationRuntime
import atom.automation.task.NotifyMode
import atom.automation.task.ScheduledTask
import atom.core.llm.ToolSpec
import atom.core.tool.Risk
import atom.core.tool.Tool
import atom.core.tool.ToolContext
import atom.core.tool.ToolResult
import atom.core.tool.optBoolean
import atom.core.tool.optInt
import atom.core.tool.optString
import atom.core.tool.schema
import atom.core.tool.string
import kotlinx.serialization.json.JsonObject
import java.time.Instant
import java.time.ZoneId
import java.util.UUID

private class SimpleTool(
    name: String,
    description: String,
    parameters: JsonObject,
    override val risk: Risk,
    private val approval: (suspend (JsonObject) -> String?)? = null,
    /** An error for the model instead of asking the user, when the call cannot work; see [Tool.refuseBeforeApproval]. */
    private val refusal: (suspend (JsonObject) -> String?)? = null,
    /** Runs with the call's [ToolContext] as receiver (for the run's limits). */
    private val body: suspend ToolContext.(JsonObject) -> ToolResult,
) : Tool {
    override val spec = ToolSpec(name, description, parameters)
    override suspend fun run(args: JsonObject, ctx: ToolContext): ToolResult =
        runCatching { ctx.body(args) }.getOrElse { ToolResult.error(it.message ?: it::class.simpleName ?: "error") }

    override suspend fun refuseBeforeApproval(args: JsonObject): String? {
        val check = refusal ?: return null
        return try {
            check(args)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
    }

    override suspend fun approvalText(args: JsonObject): String? {
        val text = approval ?: return null
        return try {
            text(args)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
    }
}

/**
 * The last sentence compiled for an approval, so the call that follows the user's yes saves exactly the rule they
 * approved (and the model compiles it once, not twice).
 */
private class CompileCache {
    private var sentence: String? = null
    private var result: CompileResult? = null

    @Synchronized
    fun put(sentence: String, result: CompileResult) {
        this.sentence = sentence
        this.result = result
    }

    @Synchronized
    fun peek(sentence: String): CompileResult? = result.takeIf { this.sentence == sentence }

    @Synchronized
    fun take(sentence: String): CompileResult? {
        val hit = result.takeIf { this.sentence == sentence }
        this.sentence = null
        result = null
        return hit
    }
}

/** Chat tools for creating and managing scheduled tasks and automations. */
internal object AutomationTools {
    /**
     * Added to what the model reads after saving, so its answer tells the user what they can do in plain words. Ids
     * and tool names are for the model only; a small model otherwise lists commands like "scheduled_task_manage id=…"
     * for the user to type.
     */
    const val MANAGE_HINT_TASK = "Tell the user in plain words: they can pause, change or delete it under Scheduled Tasks " +
        "in the menu, or just ask you. Never show the id or a tool name to the user."
    const val MANAGE_HINT_RULE = "Tell the user in plain words: they can turn it off, change or delete it under Automations, " +
        "or just ask you. Never show the id or a tool name to the user."

    fun all(rt: AutomationRuntime): List<Tool> {
        val compiled = CompileCache()
        return tools(rt, compiled)
    }

    private fun tools(rt: AutomationRuntime, compiled: CompileCache): List<Tool> = listOf(
        SimpleTool(
            "scheduled_task_create",
            "Create a scheduled task: ATOM runs the prompt on a schedule and notifies the result. Schedule examples: " +
                "'daily 21:00', 'weekdays 07:45', 'weekly mon,thu 09:00', 'every 2h', 'cron 0 9 * * 1-5'; once: 'in 30m', " +
                "'at 18:00' (the next 18:00, local time), 'tomorrow 9am'. For a follow-up (\"remind me if Rahul hasn't " +
                "replied by 6\"), schedule it once and write a prompt that checks first and only then reminds.",
            schema {
                string("name", "Short task name", required = true)
                string("prompt", "What ATOM should do on each run", required = true)
                string("schedule", "When to run", required = true)
                string("notify", "When to notify", enum = listOf("every_run", "on_change", "silent"))
                string("capabilities", "Comma list from web, device_read, device_control, terminal, mcp, app_ui; empty for chat only. Omitted: web and device_read only")
                boolean("quiet_hours", "Defer runs between 23:00 and 07:30")
                integer("max_minutes", "Longest a run may take, 1-${ScheduledTask.MAX_MINUTES_LIMIT} minutes. Omitted: the default (usually 15)")
            },
            Risk.Sensitive,
        ) { a ->
            val now = Instant.now()
            val schedule = ScheduleText.parse(a.string("schedule"), now)
            schedule.problem(now)?.let { return@SimpleTool ToolResult.error(it) }
            val caps = a.optString("capabilities")?.split(',')?.mapNotNull { Capability.fromTag(it) }?.toSet() ?: Capability.DEFAULT
            val task = ScheduledTask(
                id = UUID.randomUUID().toString(),
                name = a.string("name").take(60),
                prompt = a.string("prompt"),
                schedule = schedule,
                notify = when (a.optString("notify")) { "on_change" -> NotifyMode.OnChange; "silent" -> NotifyMode.Silent; else -> NotifyMode.EveryRun },
                capabilities = caps,
                quietHours = QuietHours(enabled = a.optBoolean("quiet_hours") ?: false),
                maxMinutes = (a.optInt("max_minutes") ?: ScheduledTask.newTaskMinutes).coerceIn(1, ScheduledTask.MAX_MINUTES_LIMIT),
            )
            rt.tasks.save(task)
            val saved = rt.state.task(task.id)!!
            ToolResult.ok(
                "Created \"${saved.name}\" (${ScheduleText.describe(saved.schedule)}), id ${saved.id}. Next run: ${next(saved)}.\n" +
                    MANAGE_HINT_TASK,
            )
        },
        SimpleTool("scheduled_task_list", "List scheduled tasks with id, schedule, status and next run.", schema(), Risk.Read) {
            val tasks = rt.state.value.tasks
            if (tasks.isEmpty()) return@SimpleTool ToolResult.ok("No scheduled tasks.")
            ToolResult.ok(tasks.joinToString("\n") { t ->
                val last = rt.state.runsOf(t.id).firstOrNull()
                "- ${t.name} [${t.id}] ${ScheduleText.describe(t.schedule)}; " + (if (t.enabled) "on, next ${next(t)}" else "off" + (t.pausedReason?.let { " ($it)" } ?: "")) +
                    (last?.let { "; last: ${it.status.label}" } ?: "")
            })
        },
        SimpleTool(
            "scheduled_task_manage",
            "Enable, disable, run now or stop a scheduled task by id, or change how long its runs may take.",
            schema {
                string("id", "Task id from scheduled_task_list", required = true)
                string("action", "What to do", required = true, enum = listOf("enable", "disable", "run_now", "stop", "set_max_minutes"))
                integer("max_minutes", "With set_max_minutes: the longest a run may take, 1-${ScheduledTask.MAX_MINUTES_LIMIT} minutes")
            },
            Risk.Act,
        ) { a ->
            val id = a.string("id")
            val task = rt.state.task(id) ?: return@SimpleTool ToolResult.error("No task with id $id")
            when (a.string("action")) {
                "enable" -> rt.tasks.setEnabled(id, true)
                "disable" -> rt.tasks.setEnabled(id, false)
                "run_now" -> rt.tasks.runNow(id)?.let { return@SimpleTool ToolResult.error("Not started: $it") }
                "stop" -> rt.tasks.stop(id)
                "set_max_minutes" -> {
                    val minutes = a.optInt("max_minutes")?.takeIf { it in 1..ScheduledTask.MAX_MINUTES_LIMIT }
                        ?: return@SimpleTool ToolResult.error("Give max_minutes between 1 and ${ScheduledTask.MAX_MINUTES_LIMIT}.")
                    rt.tasks.save(task.copy(maxMinutes = minutes))
                    return@SimpleTool ToolResult.ok("\"${task.name}\" may now run for up to $minutes minutes.")
                }
                else -> return@SimpleTool ToolResult.error("Unknown action")
            }
            ToolResult.ok("Done: ${a.string("action")} \"${task.name}\".")
        },
        SimpleTool(
            "scheduled_task_delete",
            "Delete a scheduled task and its run history.",
            schema { string("id", "Task id", required = true) },
            Risk.Sensitive,
        ) { a ->
            val task = rt.state.task(a.string("id")) ?: return@SimpleTool ToolResult.error("No such task")
            rt.tasks.delete(task.id)
            ToolResult.ok("Deleted \"${task.name}\".")
        },
        SimpleTool(
            "automation_create",
            "Create an event-driven automation from one plain sentence, e.g. 'When I plug in the charger after 11 PM, " +
                "turn on Do Not Disturb'. It is compiled once into a trigger, conditions and steps; no model runs at event " +
                "time unless a step asks for it. Returns the compiled rule. For a reminder or a job at a time or on a repeat with " +
                "no event (\"remind me at 9:00\", \"every morning summarise my mail\"), use scheduled_task_create instead.",
            schema {
                string("sentence", "The automation in the user's words", required = true)
                boolean("enabled", "Switch it on right away (default true)")
            },
            Risk.Sensitive,
            // Compiled before the approval: a sentence that does not compile goes straight back to the model with
            // what to do instead, so the user is never asked to approve something that cannot be saved.
            refusal = { a ->
                val sentence = a.string("sentence")
                // A reminder at a time is told apart from its words, or from the user's own request, before the
                // compile's model round.
                reminderInstead(sentence)?.let { return@SimpleTool it }
                val result = Automations.compiler.compile(sentence)
                compiled.put(sentence, result)
                if (result.ok) result.rule?.let { scheduledTaskInstead(it, sentence) } else notCompiled(result)
            },
            approval = { a ->
                val sentence = a.string("sentence")
                val result = compiled.peek(sentence) ?: Automations.compiler.compile(sentence).also { compiled.put(sentence, it) }
                approvalPreview(result)
            },
        ) { a ->
            val sentence = a.string("sentence")
            reminderInstead(sentence)?.let { return@SimpleTool ToolResult.error(it) }
            val result = compiled.take(sentence) ?: Automations.compiler.compile(sentence)
            val rule = result.rule
            if (rule == null || !result.ok) return@SimpleTool ToolResult.error(notCompiled(result))
            scheduledTaskInstead(rule, sentence)?.let { return@SimpleTool ToolResult.error(it) }
            val saved = rt.rules.save(rule.copy(enabled = a.optBoolean("enabled") ?: true))
            val conflicts = ConflictDetector.conflictsFor(saved.id, rt.conflicts())
            ToolResult.ok(buildString {
                append("Saved \"${saved.name}\" [${saved.id}]").append(if (saved.enabled) " (on)" else " (off)").append(".\n")
                append("When: ${Triggers.describe(saved.trigger)}\n")
                if (saved.once) append("Runs once, then switches itself off.\n")
                saved.conditions.forEach { append("Only if: ${atom.automation.rule.Conditions.describe(it)}\n") }
                saved.actions.forEachIndexed { i, s -> append("${i + 1}. ${s.describe()}\n") }
                append("Battery: ${BatteryEstimator.estimate(saved).level.label}\n")
                if (result.warnings.isNotEmpty()) append("Notes: ${result.warnings.joinToString("; ")}\n")
                conflicts.forEach { c -> append("Conflict: ${c.message { id -> rt.state.rule(id)?.name ?: id }}\n") }
                append(MANAGE_HINT_RULE)
            }.trim())
        },
        SimpleTool("automation_list", "List automations with id, trigger, steps and on/off state.", schema(), Risk.Read) {
            val rules = rt.state.value.rules
            if (rules.isEmpty()) return@SimpleTool ToolResult.ok("No automations.")
            ToolResult.ok(rules.joinToString("\n") { r ->
                "- ${r.name} [${r.id}] ${if (r.enabled) "on" else "off"}${if (r.once) ", one time" else ""}: ${Triggers.describe(r.trigger)} -> " +
                    r.actions.joinToString("; ") { it.describe() }
            })
        },
        SimpleTool(
            "automation_set_enabled",
            "Switch an automation on or off by id.",
            schema {
                string("id", "Automation id", required = true)
                boolean("enabled", "On or off", required = true)
            },
            Risk.Act,
        ) { a ->
            val rule = rt.state.rule(a.string("id")) ?: return@SimpleTool ToolResult.error("No such automation")
            val on = a.optBoolean("enabled") ?: return@SimpleTool ToolResult.error("Missing enabled")
            rt.rules.setEnabled(rule.id, on)
            ToolResult.ok("\"${rule.name}\" is now ${if (on) "on" else "off"}.")
        },
        SimpleTool(
            "automation_delete",
            "Delete an automation and its history.",
            schema { string("id", "Automation id", required = true) },
            Risk.Sensitive,
        ) { a ->
            val rule = rt.state.rule(a.string("id")) ?: return@SimpleTool ToolResult.error("No such automation")
            rt.rules.delete(rule.id)
            ToolResult.ok("Deleted \"${rule.name}\".")
        },
    )

    /**
     * Why [sentence] is a scheduled task and not an automation, from its own words or from the user's latest request
     * in this run ([RunTrust] carries what the user wrote), or null to compile it.
     */
    private suspend fun reminderInstead(sentence: String): String? {
        // The user's own request first: asked "Every day at 9am remind me to drink water", a small model wrote "When I
        // wake up at 9:00 AM, remind me to drink water", which lost "every day" and gave a reminder for once (phone
        // test e, run 53134241628). The model's sentence counts only when the request is not a reminder at that time.
        val words = kotlinx.coroutines.currentCoroutineContext()[atom.core.agent.RunTrust]?.userWords?.invoke()
        words?.let { TimedReminder.insteadForRequest(it, sentence) }?.let { return it }
        return TimedReminder.instead(sentence)
    }

    /**
     * What the model gets when an automation sentence does not compile: the problem, then what to call instead. A
     * plain reminder or repeating job at a time is a scheduled task; anything else needs an event to start it.
     */
    internal fun notCompiled(result: CompileResult): String =
        "Could not build an automation from that sentence (${result.errors.joinToString("; ").ifBlank { "unknown error" }}). " +
            "Nothing was saved and the user was not asked. " +
            "For a reminder or a task at a time or on a repeat (\"at 9:00 remind me to drink water\", \"every morning at 8\"), " +
            "call scheduled_task_create instead, with schedule set to the time (e.g. \"daily 09:00\", \"at 18:00\") and " +
            "prompt set to what to do (e.g. \"Remind me to drink water\"). " +
            "Otherwise call automation_create again with the sentence as \"When <event>, <action>\", e.g. " +
            "\"When I plug in the charger, turn on Do Not Disturb\"."

    /**
     * A rule that is only a reminder at a time (a time trigger, no conditions, and only notify or "Ask ATOM" steps)
     * is a scheduled task: it shows in the user's scheduled tasks, honours quiet hours and reports each run. Returns
     * the error for the model, with the exact scheduled_task_create arguments to copy, or null for a real automation
     * (timed rules with direct device steps still save: they run without the model).
     */
    internal fun scheduledTaskInstead(rule: Rule, sentence: String): String? {
        val trigger = rule.trigger as? Trigger.Time ?: return null
        if (rule.conditions.isNotEmpty()) return null
        if (rule.actions.isEmpty() || !rule.actions.all { it is Action.Notify || it is Action.Agent }) return null
        val schedule = if (rule.once) trigger.schedule.replace(Regex("^daily\\s+"), "at ") else trigger.schedule
        val args = kotlinx.serialization.json.buildJsonObject {
            put("name", kotlinx.serialization.json.JsonPrimitive(rule.name.ifBlank { "Reminder" }))
            put("schedule", kotlinx.serialization.json.JsonPrimitive(schedule))
            put("prompt", kotlinx.serialization.json.JsonPrimitive(reminderPrompt(rule, sentence)))
        }
        return "This is a reminder at a time, so it is a scheduled task, not an automation. Nothing was saved and the " +
            "user was not asked. Call scheduled_task_create now with these arguments: $args"
    }

    /** What a scheduled reminder should do: the user's own "remind me ..." words when there are some, else the steps. */
    internal fun reminderPrompt(rule: Rule, sentence: String): String {
        Regex("\\bremind me\\b[^.!?\\n]*", RegexOption.IGNORE_CASE).find(sentence)?.value?.trim()?.trimEnd(',', ';')
            ?.takeIf { it.length > "remind me".length + 2 }
            ?.let { return it.replaceFirstChar { c -> c.uppercase() } }
        val steps = rule.actions.mapNotNull {
            when (it) {
                is Action.Agent -> it.prompt.trim().takeIf(String::isNotEmpty)
                is Action.Notify -> "Remind me: " + listOf(it.title, it.text).filter { s -> s.isNotBlank() && s != "ATOM" }.joinToString(" - ").ifBlank { rule.name }
                else -> null
            }
        }
        return steps.joinToString("; then ").ifBlank { sentence.trim().ifBlank { rule.name } }
    }

    /**
     * What the approval for automation_create shows: the compiled trigger, conditions and steps, with the
     * capabilities each agent step and the direct steps get, so the user approves what will actually run.
     */
    internal fun approvalPreview(result: CompileResult): String {
        val rule = result.rule
        if (rule == null || !result.ok) {
            return "Create an automation (it could not be compiled: ${result.errors.joinToString("; ").ifBlank { "unknown error" }})"
        }
        return buildString {
            append("Create automation \"${rule.name}\"").append(if (rule.once) " (runs once, then switches off)" else "").append("\n")
            append("When: ${Triggers.describe(rule.trigger)}\n")
            rule.conditions.forEach { append("Only if: ${atom.automation.rule.Conditions.describe(it)}\n") }
            rule.actions.forEachIndexed { i, s ->
                append("${i + 1}. ${s.describe()}")
                if (s is Action.Agent) append(" - may use: ${Capability.describe(s.capabilities)}")
                append("\n")
            }
            if (rule.actions.any { it is Action.Tool }) append("Direct steps may use: ${Capability.describe(rule.stepCapabilities)}\n")
        }.trim()
    }

    private fun next(t: ScheduledTask): String {
        val now = Instant.now()
        val at = t.nextRunAt?.let(Instant::ofEpochMilli) ?: Planner.next(t.schedule, t.quietHours, now, ZoneId.systemDefault())
        return at?.let { ScheduleText.relative(it, now) } ?: "none"
    }
}
