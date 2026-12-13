package atom.app.integration

import atom.device.switches.ToolSwitches
import android.content.Context
import atom.app.AppGraph
import atom.app.data.Conversation
import atom.app.data.EngineSelection
import atom.app.data.ModelRole
import atom.app.data.ProviderStore
import atom.app.data.TitleSource
import atom.app.feature.Features
import atom.app.agent.ToolFamilies
import atom.automation.Capability
import atom.automation.CapabilityTools
import atom.automation.EngineProvider
import atom.automation.ModelChoice
import atom.automation.ModelChoiceProvider
import atom.automation.RunLauncher
import atom.automation.RunRequest
import atom.automation.turnContext
import atom.automation.ToolInvoker
import atom.automation.ToolOrigin
import atom.automation.EngineSelection as CompileEngine
import atom.core.agent.RunTrust
import atom.core.agent.Taint
import atom.core.agent.ToolGate
import atom.core.llm.ToolSpec
import atom.core.tool.Tool
import atom.core.tool.ToolContext
import atom.core.tool.ToolResult
import atom.device.DeviceTools
import atom.linux.LinuxTools
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonObject

/** Model ids offered to scheduled tasks: "cloud:<provider>/<model>" or "local:<installed id>". */
internal object ModelIds {
    fun encode(selection: EngineSelection): String = when (selection) {
        is EngineSelection.Cloud -> "cloud:${selection.providerId}/${selection.model}"
        is EngineSelection.Local -> "local:${selection.installedModelId}"
    }

    fun decode(id: String): EngineSelection? = when {
        id.startsWith("cloud:") -> id.removePrefix("cloud:").let { rest ->
            val slash = rest.indexOf('/')
            if (slash <= 0 || slash == rest.lastIndex) null else EngineSelection.Cloud(rest.substring(0, slash), rest.substring(slash + 1))
        }
        id.startsWith("local:") -> id.removePrefix("local:").takeIf { it.isNotBlank() }?.let { EngineSelection.Local(it) }
        else -> null
    }
}

/**
 * Starts unattended runs through the task runner. What the AgentHost API allows is applied for real: the model
 * (the task's pin, else the "Scheduled tasks" role), the reasoning effort and the title are written into the
 * conversation before the run starts, so the runner picks them up. The capability set filters the run's tool set
 * for real ("Chat only" runs get no tools); [RunRequest.showProgress] cannot be honoured yet.
 */
class AppRunLauncher(private val graph: AppGraph) : RunLauncher {
    override fun start(request: RunRequest): String? {
        val id = request.conversationId ?: Conversation.newId()
        if (graph.tasks.isRunning(id)) return null
        runCatching { runBlocking(Dispatchers.IO) { prepare(id, request) } }
        // Text someone else wrote (the notification) goes as outside data beside the prompt, never inside it.
        return graph.tasks.start(header(request) + request.prompt, id, request.source, emptyList(), request.capabilities, request.outside?.turnContext())
    }

    private suspend fun prepare(id: String, request: RunRequest) {
        val existing = if (request.conversationId != null) graph.conversations.load(id) else null
        val pinned = request.modelId?.let(ModelIds::decode)?.takeIf { graph.modelInfo.exists(it) }
        val role = roleFor(request.source) ?: ModelRole.Scheduled
        val roleChoice = graph.modelRoles.get(role).selection?.takeIf { graph.modelInfo.exists(it) }
        val base = existing ?: Conversation.empty(id).copy(title = request.title.trim(), titleSource = if (request.title.isBlank()) TitleSource.Placeholder else TitleSource.User)
        val selection = pinned ?: roleChoice ?: base.selection
        val effort = request.reasoning
            ?: selection?.let { runCatching { graph.modelRoles.resolveReasoning(role, it, base.reasoningEffort) }.getOrNull() }
        val next = base.copy(
            selection = selection,
            reasoningEnabled = if (effort != null) true else base.reasoningEnabled,
            reasoningEffort = effort ?: base.reasoningEffort,
        )
        if (next != existing) graph.conversations.save(next)
    }

    private fun header(request: RunRequest): String {
        val allowed = Capability.describe(request.capabilities)
        // The tool set itself is filtered by the runner; this line only tells the model why some tools are absent.
        return "[${request.title} · unattended run · allowed tools: $allowed.]\n"
    }
}

/** Models a scheduled task can pin: every model of an enabled provider, plus installed on-device models. */
class AppModelChoices(private val context: Context, private val graph: AppGraph) : ModelChoiceProvider {
    override fun choices(): List<ModelChoice> {
        val cloud = ProviderStore.get(context).providers.value.filter { it.enabled }.flatMap { p ->
            p.models.map { m ->
                val s = EngineSelection.Cloud(p.id, m.id)
                ModelChoice(ModelIds.encode(s), "${p.displayName} / ${m.displayName}")
            }
        }
        // On-device models only while the optional on-device AI pack is installed.
        val local = if (!atom.app.ondevice.OnDevicePack.ready.value) emptyList() else {
            graph.models.installed.value.map { m -> ModelChoice(ModelIds.encode(EngineSelection.Local(m.id)), m.name) }
        }
        return local + cloud
    }

    override fun label(id: String?): String {
        if (id == null) return super.label(null)
        val selection = ModelIds.decode(id) ?: return id
        return runCatching { graph.modelInfo.label(selection) }.getOrDefault(id)
    }
}

/**
 * The model that compiles a sentence into an automation: the global default. The router lease is returned at
 * once; an idle on-device model stays loaded for the router's idle window, which covers one compile.
 */
class AppCompileEngine(private val graph: AppGraph) : EngineProvider {
    override suspend fun current(): CompileEngine? {
        val routed = runCatching { graph.router.acquire(null as EngineSelection?) }.getOrNull() ?: return null
        graph.router.release(routed)
        // Thinking off (or the lightest level) for a JSON answer, with room for any reasoning that remains. A cloud
        // model with a large window sees every tool; small and on-device models keep the short list.
        val brief = routed.briefReasoning()
        val big = !routed.onDevice && (routed.contextWindow ?: 0) >= 128_000
        return CompileEngine(
            routed.engine,
            routed.model,
            reasoning = brief,
            maxOutputTokens = if (routed.onDevice) 1_500 else maxOf(4_096, routed.cloudOutputTokens(brief)),
            maxTools = if (big) Int.MAX_VALUE else 150,
            toolDescriptionChars = if (big) 300 else 120,
        )
    }
}

/**
 * Calls agent tools by name outside a chat run, with the same tool set a run gets, limited like a run: a tool
 * switched off on the Tool list, or outside the automation's step capabilities, is refused (the scheduled-task and
 * automation tools are never open to a step). Every call passes the same approvals as a chat run's
 * ([ToolGate]: shell and other sensitive calls, messages to people the user did not name); nobody is there to
 * answer, so a call that would ask is declined and does not run. Phone-UI tools take the phone-control lease like a
 * run would.
 */
class AppToolInvoker(private val context: Context, private val graph: AppGraph) : ToolInvoker {
    @Volatile
    private var lastFull: List<Tool>? = null

    override fun available(): List<ToolSpec> =
        (lastFull ?: allowed(quickTools(), Capability.STEP_DEFAULT)).map { it.spec }

    override suspend fun invoke(name: String, args: JsonObject, capabilities: Set<Capability>): ToolResult =
        invoke(name, args, capabilities, userWords = "")

    override suspend fun invoke(name: String, args: JsonObject, capabilities: Set<Capability>, userWords: String): ToolResult {
        val all = fullTools()
        val tool = allowed(all, capabilities).firstOrNull { it.spec.name == name }
        if (tool == null) {
            return if (all.any { it.tool.spec.name == name }) {
                ToolResult.error("$name is not allowed for this automation's steps (allowed: ${Capability.describe(capabilities)}).")
            } else {
                ToolResult.error("Unknown tool: $name")
            }
        }
        val runId = "automation-" + UUID.randomUUID()
        val ctx = object : ToolContext {
            override val taskId: String = runId
            override suspend fun confirm(action: String): Boolean = false
        }
        val trust = RunTrust({ userWords }, Taint())
        ToolGate.admit(name, tool, args, ctx, trust) { "$name($args)" }?.let { declined ->
            return ToolResult.error(
                "$name needs your approval, so this step did not run (automation steps run with nobody there to " +
                    "approve). Use an \"Ask ATOM\" step, which asks you first. ${declined.text}",
            )
        }
        if (tool.usesPhoneUi) graph.tasks.lease.acquire(runId)
        return try {
            withTimeout(tool.timeoutMs ?: DEFAULT_TIMEOUT_MS) { withContext(trust) { tool.run(args, ctx) } }
        } catch (e: TimeoutCancellationException) {
            ToolResult.error("$name timed out.")
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            ToolResult.error("$name failed: ${e.message ?: e.javaClass.simpleName}")
        } finally {
            if (tool.usesPhoneUi) graph.tasks.lease.release(runId)
        }
    }

    /** A tool with the module it came from, for the capability classifier. */
    private class Sourced(val tool: Tool, val origin: ToolOrigin)

    private fun allowed(tools: List<Sourced>, capabilities: Set<Capability>): List<Tool> =
        CapabilityTools.filter(tools, capabilities) { ToolFamilies.familyOf(it.tool, it.origin) }.map { it.tool }

    private fun featureTools(): List<Sourced> = Features.all.flatMap { f ->
        val origin = ToolFamilies.originOf(f.id)
        runCatching { f.tools(context) }.getOrDefault(emptyList()).map { Sourced(it, origin) }
    }

    private fun linuxTools(): List<Sourced> = LinuxTools.create(context).map { Sourced(it, ToolOrigin.Linux) }

    /** Without probing the shell (that is not free): enough for listing in the rule editor. */
    private fun quickTools(): List<Sourced> = switchedOn(linuxTools() + featureTools())

    private suspend fun fullTools(): List<Sourced> =
        switchedOn(DeviceTools.create(context, graph.shell()).map { Sourced(it, ToolOrigin.Device) } + linuxTools() + featureTools())
            .also { lastFull = allowed(it, Capability.STEP_DEFAULT) }

    private fun switchedOn(tools: List<Sourced>): List<Sourced> =
        tools.filter { ToolSwitches.isToolOn(it.tool.spec.name) }.distinctBy { it.tool.spec.name }

    private companion object {
        const val DEFAULT_TIMEOUT_MS = 60_000L
    }
}
