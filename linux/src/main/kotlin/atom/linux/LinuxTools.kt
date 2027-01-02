package atom.linux

import android.content.Context
import atom.core.llm.ToolSpec
import atom.core.tool.ApprovalRequest
import atom.core.tool.PerCallRisk
import atom.core.tool.Risk
import atom.core.tool.ShellRisk
import atom.core.tool.ShellScope
import atom.core.tool.Tool
import atom.core.tool.ToolContext
import atom.core.tool.ToolResult
import atom.core.tool.optBoolean
import atom.core.tool.optInt
import atom.core.tool.optString
import atom.core.tool.schema
import atom.core.tool.string
import atom.linux.jobs.JobKind
import atom.linux.jobs.JobManager
import atom.linux.jobs.JobRecord
import atom.linux.jobs.JobRules
import atom.linux.jobs.JobState
import atom.linux.launch.LaunchSpec
import atom.linux.launch.ProcessRunner
import atom.linux.term.SessionEntry
import atom.linux.term.SessionMode
import atom.linux.term.SessionOwner
import atom.linux.term.SimpleBlock
import atom.linux.term.TerminalSessions
import atom.ui.permission.SharedStorage
import kotlinx.serialization.json.JsonObject

/**
 * Agent tools for terminals and Linux: one-shot commands, persistent sessions, background jobs, daemons and a root
 * check. Every result starts with the exact command, and output is capped.
 */
object LinuxTools {
    fun create(context: Context): List<Tool> {
        val app = context.applicationContext
        return listOf(
            RunTool(app), SessionTool(app), SessionReadTool(), JobStartTool(app), JobInfoTool(app), JobStopTool(app), RootCheckTool(app),
        )
    }

    internal const val CAP = 4_000

    internal fun parseEnv(value: String?): ShellEnv? = when (value?.lowercase()) {
        null, "", "linux" -> ShellEnv.Linux
        "android", "app", "shell" -> ShellEnv.Android
        "root", "su" -> ShellEnv.Root
        else -> null
    }

    internal const val ENV_HELP = "Where to run: \"linux\" (the installed distro, as root inside it; default, and Android's shell while Linux is not installed), " +
        "\"android\" (the phone's /system/bin/sh as the app user) or \"root\" (Android root shell via su)."

    /**
     * Where a one-shot command runs: the env named by [value], except that "linux" (or no env) runs in Android's own
     * shell while no distro is ready, instead of failing. Simple commands (echo, arithmetic, ls, cat, grep, sed) work
     * there, so a plain request does not wait for an install. Null for an unknown env name.
     */
    internal fun runEnv(value: String?, state: LinuxState): RunEnv? {
        val env = parseEnv(value) ?: return null
        val noDistro = state is LinuxState.NotInstalled || state is LinuxState.Failed || state is LinuxState.Installing
        return if (env == ShellEnv.Linux && noDistro) RunEnv(ShellEnv.Android, fellBack = true) else RunEnv(env, fellBack = false)
    }

    /** What the model is told when [runEnv] moved a command to Android's shell. */
    internal const val FELL_BACK_NOTE = "Linux is not installed, so this ran in Android's own shell; the output above is " +
        "the real result, so answer from it. Only if it says a command was not found, tell the user that command needs " +
        "Linux: ATOM's Linux screen, Install."

    /**
     * The note for a command that ran in Android's shell because Linux is not installed. A command that failed for its
     * own sake (a missing bracket: a small model once told the user to install Linux for "echo $((6*7)", comparison
     * run 53238452928) is said to be the command's fault, so Linux is named only for a command that was not found.
     */
    internal fun fellBackNote(exitCode: Int, stderr: String): String =
        if (exitCode == 0 || NOT_FOUND.containsMatchIn(stderr)) {
            FELL_BACK_NOTE
        } else {
            "Linux is not installed, so this ran in Android's own shell. The command itself failed (the error above: a " +
                "typo, a missing bracket or quote), not for lack of Linux: tell the user what the error says, or fix " +
                "the command and run it again. Do not tell the user to install Linux for it."
        }

    private val NOT_FOUND = Regex("(?i)not found|inaccessible or not found|no such file or directory")

    /** Keeps the head and the tail: errors and summaries usually sit at the end. */
    /**
     * [s] cut to about [max] characters: the start and the end, which hold the command's setup and its result. When
     * there is room, error lines from the cut middle (a failed test, a compiler error) are kept too, so the line that
     * explains a failure is not the part that goes.
     */
    internal fun cap(s: String, max: Int): String {
        if (s.length <= max) return s
        val head = max * 2 / 5
        val tail = max - head
        val budget = if (max >= 1_000) max / 5 else 0
        val errors = if (budget == 0) emptyList() else s.substring(head, s.length - tail).lineSequence()
            .filter { ERROR_LINE.containsMatchIn(it) }.map { it.trim().take(300) }.filter { it.isNotEmpty() }.toList()
        if (errors.isEmpty()) return s.take(head) + "\n… [${s.length - max} chars cut] …\n" + s.takeLast(tail)
        val kept = StringBuilder()
        for (line in errors) {
            if (kept.length + line.length + 1 > budget) break
            kept.append(line).append('\n')
        }
        val room = max - kept.length
        val h = room * 2 / 5
        val t = room - h
        return s.take(h) + "\n… [${s.length - h - t} chars cut; error lines from that part:]\n" + kept + "… […] …\n" + s.takeLast(t)
    }

    private val ERROR_LINE = Regex("(?i)\\b(error|fail(ed|ure)?|fatal|exception|traceback|panic|denied|not found|cannot|undefined)\\b")

    internal fun linuxProblem(env: LinuxEnv): String? = when (val s = env.state.value) {
        is LinuxState.Ready -> if (s.rootLost) {
            "Linux is set to Root mode but root access is gone. Ask the user to switch Linux to Standard mode (PRoot) on the Linux screen."
        } else {
            null
        }
        is LinuxState.Installing -> "Linux (${s.distro.displayName}) is still being installed (${s.step}, ${(s.progress * 100).toInt()}%). " +
            "Wait for it to finish, or run a command that needs only Android's own tools (ls, cp, mv, cat, find on /sdcard) now with env \"android\"."
        else -> "Linux is not installed on this phone. Ask the user to open ATOM's Linux screen and tap Install " +
            "(Alpine is about 4 MB; Debian is larger but has more packages), then try again."
    }

    /** Where a command in [env] runs, for [ShellRisk]; [cwdKnown] is false for a session whose cwd may have moved. */
    internal fun scope(app: Context, env: ShellEnv, cwdKnown: Boolean = true): ShellScope = when (env) {
        ShellEnv.Linux -> {
            val chroot = (LinuxEnv.get(app).state.value as? LinuxState.Ready)?.mode == RunMode.Chroot
            ShellScope.distro(app.packageName, privileged = chroot).let { if (cwdKnown) it else it.copy(cwd = null) }
        }
        ShellEnv.Android, ShellEnv.Root -> ShellScope.android(
            packageName = app.packageName,
            dataDir = app.applicationInfo.dataDir,
            cacheDir = app.cacheDir.path,
            workDirs = listOf(LinuxEnv.get(app).paths.workspace.path),
            cwd = if (!cwdKnown) null else if (env == ShellEnv.Android) app.filesDir.path else "/",
            privileged = env == ShellEnv.Root,
        )
    }

    /** The risk of running [command] in the env named by [envName] (null = linux); an unknown env asks. */
    internal fun commandRisk(app: Context, command: String, envName: String?, cwdKnown: Boolean = true): Risk {
        val env = parseEnv(envName) ?: return Risk.Sensitive
        // Every command asks unless the task's grant covers it (ShellRisk.AUTO_RUN_PROVEN is off).
        return ShellRisk.approvalRisk(command, scope(app, env, cwdKnown))
    }

    /** The approval prompt for [command] in the env named by [envName]: the whole command and why it asks. */
    internal fun commandApproval(app: Context, command: String, envName: String?, cwdKnown: Boolean = true): ApprovalRequest {
        val env = parseEnv(envName) ?: ShellEnv.Root
        return ShellRisk.approval(command, scope(app, env, cwdKnown), where(env))
    }

    internal fun where(env: ShellEnv) = when (env) {
        ShellEnv.Linux -> "the Linux terminal"
        ShellEnv.Android -> "Android's shell"
        ShellEnv.Root -> "a root shell"
    }

    /**
     * Why the agent may not use session [id] ([entry]), or null when the agent opened it. The user's own terminals
     * are theirs: the agent cannot send to, read, list or close them.
     */
    internal fun agentSessionProblem(id: String, entry: SessionEntry): String? =
        if (entry.owner == SessionOwner.Agent) null
        else "Session $id belongs to the user, not the agent; the agent can only use its own sessions."

    internal fun blockText(command: String, b: SimpleBlock?, max: Int = CAP): String = buildString {
        append("$ ").append(command).append('\n')
        if (b == null) {
            append("(no output yet)")
            return@buildString
        }
        val out = b.outputText()
        if (out.isNotEmpty()) append(cap(out, max)).append('\n')
        append(if (b.running) "[still running: send input with action=send, or read again later]" else "[exit ${b.exitCode}]")
    }
}

private class RunTool(private val app: Context) : Tool, PerCallRisk {
    override val risk = Risk.Sensitive

    // Every command asks, or runs under the task's grant (see ShellRisk.AUTO_RUN_PROVEN).
    override fun riskFor(args: JsonObject): Risk = LinuxTools.commandRisk(app, args.optString("command").orEmpty(), envName(args))

    override fun approvalRequest(args: JsonObject): ApprovalRequest =
        LinuxTools.commandApproval(app, args.optString("command").orEmpty(), envName(args))

    /** The env the command will really run in, so the approval names the right shell. */
    private fun envName(args: JsonObject): String? {
        val raw = args.optString("env")
        val run = LinuxTools.runEnv(raw, LinuxEnv.get(app).state.value) ?: return raw
        return if (run.fellBack) "android" else raw
    }
    // timeout_s goes up to 600; the command enforces its own limit, this only has to outlast it.
    override val timeoutMs: Long = 615_000
    override val spec = ToolSpec(
        name = "terminal_run",
        description = "Run one shell command and wait for it. In Linux you are root inside the distro: install software " +
            "with `apk add` (Alpine) or `apt-get install -y` (Debian); git, curl, jq, rg, fd, sqlite are there after the " +
            "base tools; /workspace is your private working folder and /sdcard the phone's shared storage. Each call is a " +
            "fresh login shell (chain with &&). Without Linux installed it runs in Android's own shell, which is enough for " +
            "simple commands. For long work use terminal_job_start; for interactive programs use terminal_session.",
        parameters = schema {
            string("command", "The sh command line.", required = true)
            string("env", LinuxTools.ENV_HELP, enum = listOf("linux", "android", "root"))
            integer("timeout_s", "Seconds before it and everything it started is killed, 1-600. Default 120.")
        },
    )

    override suspend fun run(args: JsonObject, ctx: ToolContext): ToolResult {
        val command = args.string("command")
        val linux = LinuxEnv.get(app)
        val run = LinuxTools.runEnv(args.optString("env"), linux.state.value)
            ?: return ToolResult.error("Unknown env; use linux, android or root.")
        val env = run.env
        val timeout = (args.optInt("timeout_s") ?: 120).coerceIn(1, 600) * 1_000L
        val r = when (env) {
            ShellEnv.Linux -> {
                LinuxTools.linuxProblem(linux)?.let { return ToolResult.error(it) }
                linux.run(command, timeout)
            }
            ShellEnv.Android -> ProcessRunner.run(LaunchSpec(listOf("/system/bin/sh", "-c", command), linux.hostEnv(), app.filesDir.path), timeout, LinuxEnv.OUTPUT_CAP)
            ShellEnv.Root -> {
                if (!linux.probeRoot().root) return ToolResult.error("Root access is not available on this phone (su did not grant root).")
                ProcessRunner.run(LaunchSpec(AndroidShell.rootArgv(app, command), linux.hostEnv(), "/"), timeout, LinuxEnv.OUTPUT_CAP)
            }
        }
        val body = buildString {
            append("$ ").append(command).append("   [").append(env.label).append("]\n")
            append("exit ").append(r.exitCode)
            if (r.timedOut) append(" (timed out after ${timeout / 1000}s; killed)")
            // The model's window decides how much output it sees (3,900 and 1,000 characters for small ones).
            val stdoutMax = ctx.limits.terminalStdoutChars.let { if (r.stderr.isBlank()) it else it - 1_000 }
            if (r.stdout.isNotBlank()) append("\nstdout:\n").append(LinuxTools.cap(r.stdout.trimEnd(), stdoutMax))
            if (r.stderr.isNotBlank()) append("\nstderr:\n").append(LinuxTools.cap(r.stderr.trimEnd(), ctx.limits.terminalStderrChars))
            if (r.stdout.isBlank() && r.stderr.isBlank()) append(" (no output)")
            // Without All files access, Android leaves other apps' files out of what ATOM's shell sees in shared
            // storage: an empty `ls` or `find` there is not proof that nothing is there. Root sees everything.
            if (env != ShellEnv.Root && SharedStorage.mentions(command)) append(SharedStorage.note(app, "Seeing other apps' files in shared storage"))
            if (run.fellBack) append("\n(").append(LinuxTools.fellBackNote(r.exitCode, r.stderr)).append(')')
        }
        return ToolResult(body, isError = r.exitCode != 0)
    }
}

private class SessionTool(private val app: Context) : Tool, PerCallRisk {
    override val risk = Risk.Sensitive

    // A session keeps its own state (cwd, variables, aliases, a program that is still running and reads the input), so
    // nothing sent to it can be proven harmless: every send asks, unless the user allowed commands for this task.
    // Opening asks too: it starts a login shell, which runs the distro's start-up files (.profile, /etc/profile).
    override fun riskFor(args: JsonObject): Risk = when (args.optString("action")) {
        "close" -> Risk.Act
        else -> Risk.Sensitive
    }

    override fun approvalRequest(args: JsonObject): ApprovalRequest? {
        if (args.optString("action") == "open") {
            val env = LinuxTools.parseEnv(args.optString("env")) ?: ShellEnv.Root
            return ApprovalRequest(
                action = "Open a terminal session (${LinuxTools.where(env)})",
                reason = "Asks because a session starts a login shell, which runs its start-up files.",
                taskGrantable = true,
            )
        }
        if (args.optString("action") != "send") return null
        val id = args.optString("id").orEmpty()
        val input = args.optString("input").orEmpty()
        val env = TerminalSessions.find(id)?.env ?: ShellEnv.Root
        return ApprovalRequest(
            action = "Send to terminal session $id (${LinuxTools.where(env)}):\n$input",
            reason = "Asks because a terminal session keeps its own state, so what this input does cannot be checked ahead.",
            taskGrantable = true,
            alwaysAsk = ShellRisk.looksDestructive(input, LinuxTools.scope(app, env, cwdKnown = false)),
        )
    }
    // open waits up to 15 s for the shell, send up to wait_s (120 s max).
    override val timeoutMs: Long = 140_000
    override val spec = ToolSpec(
        name = "terminal_session",
        description = "A persistent shell that keeps its state (cwd, variables, running programs) between calls, also " +
            "shown to the user in the terminal. action=open returns an id. action=send runs a command, or, while one is " +
            "still running (a REPL, a prompt), sends it as input; it waits up to wait_s for the result. action=close ends it.",
        parameters = schema {
            string("action", "open, send or close.", required = true, enum = listOf("open", "send", "close"))
            string("id", "Session id (for send and close).")
            string("input", "The command or input line (for send).")
            string("env", LinuxTools.ENV_HELP + " For open.", enum = listOf("linux", "android", "root"))
            integer("wait_s", "Seconds to wait for the command to finish, 0-120. Default 20.")
            boolean("interrupt", "For send: press Ctrl-C first.")
        },
    )

    override suspend fun run(args: JsonObject, ctx: ToolContext): ToolResult {
        when (args.string("action")) {
            "open" -> {
                val env = LinuxTools.parseEnv(args.optString("env")) ?: return ToolResult.error("Unknown env.")
                val linux = LinuxEnv.get(app)
                if (env == ShellEnv.Linux) LinuxTools.linuxProblem(linux)?.let { return ToolResult.error(it) }
                if (env == ShellEnv.Root && !linux.probeRoot().root) return ToolResult.error("Root access is not available.")
                val entry = try {
                    TerminalSessions.open(app, SessionMode.Simple, env, 120, 40, SessionOwner.Agent)
                } catch (e: IllegalStateException) {
                    return ToolResult.error(e.message ?: "Could not open a session.")
                }
                entry.simple?.awaitReady(15_000)
                return ToolResult.ok("Opened session ${entry.id} (${env.label}). Send commands with action=send, id=${entry.id}.")
            }
            "send" -> {
                val id = args.optString("id") ?: return ToolResult.error("Missing id.")
                val input = args.optString("input") ?: return ToolResult.error("Missing input.")
                val entry = TerminalSessions.find(id) ?: return ToolResult.error("No session $id (it may have been closed).")
                LinuxTools.agentSessionProblem(id, entry)?.let { return ToolResult.error(it) }
                val simple = entry.simple ?: return ToolResult.error("Session $id is a console session; the agent can only use its own sessions.")
                if (entry.terminal?.exitCode?.value != null) return ToolResult.error("Session $id has ended; open a new one.")
                val wait = (args.optInt("wait_s") ?: 20).coerceIn(0, 120) * 1_000L
                if (args.optBoolean("interrupt") == true) simple.interrupt()
                val blockId = simple.send(input)
                return if (blockId != null) {
                    val b = simple.awaitBlock(blockId, wait)
                    ToolResult(LinuxTools.blockText(input, b, ctx.limits.terminalLogChars), isError = b?.exitCode?.let { it != 0 } == true)
                } else {
                    simple.awaitQuiet(800, wait)
                    val b = simple.blocks.value.lastOrNull()
                    ToolResult.ok("(input sent to the running command)\n" + LinuxTools.blockText(b?.command ?: input, b, ctx.limits.terminalLogChars))
                }
            }
            "close" -> {
                val id = args.optString("id") ?: return ToolResult.error("Missing id.")
                val entry = TerminalSessions.find(id) ?: return ToolResult.error("No session $id.")
                LinuxTools.agentSessionProblem(id, entry)?.let { return ToolResult.error(it) }
                TerminalSessions.close(id)
                return ToolResult.ok("Closed session $id; everything it started was stopped.")
            }
            else -> return ToolResult.error("action must be open, send or close.")
        }
    }
}

private class SessionReadTool : Tool {
    override val risk = Risk.Read
    override val timeoutMs: Long = 130_000
    override val spec = ToolSpec(
        name = "terminal_session_read",
        description = "Read the latest command and output of a terminal_session (e.g. after a long command), or list your open " +
            "sessions when id is omitted. The user's own terminals are not listed or readable.",
        parameters = schema {
            string("id", "Session id; omit to list your open sessions.")
            integer("wait_s", "Seconds to wait for a running command to finish first, 0-120. Default 0.")
        },
    )

    override suspend fun run(args: JsonObject, ctx: ToolContext): ToolResult {
        val id = args.optString("id")
        if (id == null) {
            val list = TerminalSessions.sessions.value.filter { it.owner == SessionOwner.Agent }
            if (list.isEmpty()) return ToolResult.ok("No agent terminal sessions are open.")
            return ToolResult.ok(list.joinToString("\n") { s ->
                val state = if (s.terminal?.exitCode?.value != null) "ended" else "running"
                "${s.id}: ${s.title} (${s.mode.name.lowercase()}, $state)"
            })
        }
        val entry = TerminalSessions.find(id) ?: return ToolResult.error("No session $id.")
        LinuxTools.agentSessionProblem(id, entry)?.let { return ToolResult.error(it) }
        val simple = entry.simple
        if (simple == null) {
            val text = entry.terminal?.screen?.value?.text().orEmpty()
            return ToolResult.ok("Screen of ${entry.title}:\n" + LinuxTools.cap(text, ctx.limits.terminalLogChars))
        }
        val wait = (args.optInt("wait_s") ?: 0).coerceIn(0, 120) * 1_000L
        val last = simple.blocks.value.lastOrNull() ?: return ToolResult.ok("No commands run in $id yet.")
        val b = if (last.running && wait > 0) simple.awaitBlock(last.id, wait) else last
        return ToolResult.ok(LinuxTools.blockText(b?.command ?: "", b, ctx.limits.terminalLogChars))
    }
}

private class JobStartTool(private val app: Context) : Tool, PerCallRisk {
    override val risk = Risk.Sensitive

    override fun riskFor(args: JsonObject): Risk = LinuxTools.commandRisk(app, args.optString("command").orEmpty(), args.optString("env"))

    override fun approvalRequest(args: JsonObject): ApprovalRequest =
        LinuxTools.commandApproval(app, args.optString("command").orEmpty(), args.optString("env"))

    override val spec = ToolSpec(
        name = "terminal_job_start",
        description = "Start a command in the background; it keeps running after your reply ends and the user is notified " +
            "when it completes, fails or times out. kind=job (default) has a time limit (10 minutes unless the user changed " +
            "it). kind=daemon (a server: sshd, http server...) has no limit, needs a unique name and runs until stopped " +
            "or the phone restarts. Check on it with terminal_job_info.",
        parameters = schema {
            string("command", "The sh command line.", required = true)
            string("kind", "job or daemon.", enum = listOf("job", "daemon"))
            string("name", "Daemon name (required for daemons), or a short title for a job.")
            string("env", LinuxTools.ENV_HELP, enum = listOf("linux", "android", "root"))
            integer("timeout_minutes", "Job time limit in minutes; cannot exceed the user's cap.")
        },
    )

    override suspend fun run(args: JsonObject, ctx: ToolContext): ToolResult {
        val command = args.string("command")
        val kind = if (args.optString("kind") == "daemon") JobKind.Daemon else JobKind.Job
        val env = LinuxTools.parseEnv(args.optString("env")) ?: return ToolResult.error("Unknown env.")
        if (env == ShellEnv.Linux) LinuxTools.linuxProblem(LinuxEnv.get(app))?.let { return ToolResult.error(it) }
        if (kind == JobKind.Daemon && args.optString("name").isNullOrBlank()) return ToolResult.error("A daemon needs a name.")
        val r = try {
            JobManager.get(app).start(kind, env, command, args.optString("name"), args.optInt("timeout_minutes"))
        } catch (e: IllegalStateException) {
            return ToolResult.error(e.message ?: "Could not start.")
        }
        val limit = if (r.timeoutMs > 0) "time limit ${r.timeoutMs / 60_000} min" else "no time limit"
        return ToolResult.ok("$ $command   [${env.label}]\nStarted ${if (kind == JobKind.Daemon) "daemon ${r.name}" else "job"} ${r.id} ($limit). Logs: terminal_job_info id=${r.id}.")
    }
}

private class JobInfoTool(private val app: Context) : Tool {
    override val risk = Risk.Read
    override val spec = ToolSpec(
        name = "terminal_job_info",
        description = "Status and log tail of background jobs and daemons. Without id or name, lists them all.",
        parameters = schema {
            string("id", "Job id.")
            string("name", "Daemon name.")
            integer("log_chars", "How much of the log end to return (up to 4000, more for models with large context windows). Default 2000.")
        },
    )

    override suspend fun run(args: JsonObject, ctx: ToolContext): ToolResult {
        val jobs = JobManager.get(app)
        val r = args.optString("id")?.let(jobs::find) ?: args.optString("name")?.let(jobs::findDaemon)
        if (r == null) {
            if (args.optString("id") != null || args.optString("name") != null) return ToolResult.error("No such job or daemon.")
            val list = jobs.jobs.value
            if (list.isEmpty()) return ToolResult.ok("No background jobs or daemons.")
            return ToolResult.ok(list.sortedByDescending { it.startedAtMs }.take(30).joinToString("\n") { line(it) })
        }
        val chars = (args.optInt("log_chars") ?: 2_000).coerceIn(0, ctx.limits.terminalLogChars)
        val log = jobs.log(r.id).let { if (it.length > chars) "…" + it.takeLast(chars) else it }
        return ToolResult.ok("${line(r)}\n$ ${r.command}\n--- log ---\n$log")
    }

    private fun line(r: JobRecord): String {
        val age = ((r.endedAtMs ?: System.currentTimeMillis()) - r.startedAtMs) / 1000
        return "${r.id} ${r.kind.name.lowercase()} \"${r.name}\" [${r.env.label}] ${r.state.name.lowercase()}" +
            (r.exitCode?.let { " exit $it" } ?: "") + " (${age}s)"
    }
}

private class JobStopTool(private val app: Context) : Tool {
    override val risk = Risk.Act
    override val spec = ToolSpec(
        name = "terminal_job_stop",
        description = "Stop a background job or daemon (and everything it started).",
        parameters = schema {
            string("id", "Job id.")
            string("name", "Daemon name.")
        },
    )

    override suspend fun run(args: JsonObject, ctx: ToolContext): ToolResult {
        val jobs = JobManager.get(app)
        val r = args.optString("id")?.let(jobs::find) ?: args.optString("name")?.let(jobs::findDaemon)
            ?: return ToolResult.error("No such job or daemon.")
        if (r.state != JobState.Running) return ToolResult.ok("${JobRules.describe(r)}; nothing to stop.")
        jobs.stop(r.id)
        return ToolResult.ok("Stopping ${r.name} (${r.id}).")
    }
}

private class RootCheckTool(private val app: Context) : Tool {
    override val risk = Risk.Read
    override val spec = ToolSpec(
        name = "terminal_root_check",
        description = "Check whether root (su) works, whether Linux can use Root mode (chroot), and how Linux is set up.",
        parameters = schema(),
    )

    override suspend fun run(args: JsonObject, ctx: ToolContext): ToolResult {
        val linux = LinuxEnv.get(app)
        val p = linux.probeRoot(force = true)
        val linuxLine = when (val s = linux.state.value) {
            is LinuxState.Ready -> "Linux: ${s.distro.displayName} ${s.release}, ${if (s.mode == RunMode.Chroot) "Root mode (chroot)" else "Standard mode (PRoot)"}" +
                (if (s.rootLost) ", root lost" else "") + ", base tools ${if (s.toolsInstalled) "installed" else "not installed"}" +
                (if (s.profiles.isNotEmpty()) ", profiles: ${s.profiles.joinToString { it.title }}" else "")
            is LinuxState.Installing -> "Linux: installing (${s.step})"
            else -> "Linux: not installed"
        }
        return ToolResult.ok(
            "Root: ${if (p.root) "available" else "not available"}\n" +
                "Private mount namespace (needed for chroot): ${if (p.privateMounts) "yes" else "no"}\n$linuxLine",
        )
    }
}
