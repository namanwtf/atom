package atom.app.integration

import android.content.Context
import android.content.Intent
import atom.app.AppGraph
import atom.app.data.EngineSelection
import atom.app.ui.MainActivity
import atom.core.agent.RunTrust
import atom.core.agent.Taint
import atom.core.agent.ToolGate
import atom.core.guide.GuideGate
import atom.core.guide.GuideIntent
import atom.core.guide.GuideRun
import atom.core.llm.ToolSpec
import atom.core.tool.Tool
import atom.core.tool.ToolContext
import atom.core.tool.ToolResult
import atom.device.Accessibility
import atom.device.DeviceTools
import atom.device.apps.AppRules
import atom.device.screen.LiveFrames
import atom.device.switches.ToolSwitches
import atom.voice.live.LiveFrame
import atom.voice.live.LiveHost
import atom.voice.ui.VoiceRoutes
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * Live mode's phone: the screen frames and the phone tools, with the same checks a chat run has. One session at
 * a time; the phone is held for the session (other runs wait) and let go when it ends.
 *
 * Nobody can tap an approval while talking, so anything that would ask (a tap that pays, deletes or posts, a
 * message to someone the user did not name, a password the user did not say) is declined, and the model tells the
 * user to do that step.
 */
internal class AppLiveHost(private val context: Context, private val graph: AppGraph) : LiveHost {
    @Volatile private var session: Session? = null

    private class Session(val runId: String, val taint: Taint, val tools: Map<String, Tool>) {
        /** Show-me mode, set from the user's newest words before each call ([GuideIntent.modeAfter]). */
        val guide = GuideRun(on = false)
    }

    override suspend fun frame(maxSide: Int): LiveFrame {
        val shot = LiveFrames.frame(maxSide) ?: return LiveFrame.Unavailable
        val jpeg = shot.jpeg
        return when {
            shot.secure -> LiveFrame.Private
            jpeg == null -> LiveFrame.Same
            else -> LiveFrame.Image(jpeg)
        }
    }

    override suspend fun tools(): List<ToolSpec> = (session ?: start()).tools.values.map { it.spec }

    override suspend fun call(name: String, args: JsonObject, userWords: String): ToolResult {
        val s = session ?: start()
        val tool = s.tools[name] ?: return ToolResult.error("Unknown tool: $name")
        s.taint.saw(userWords)
        // The model sees the screen as a picture already; a screenshot in the result would be dropped.
        val callArgs = if (name == "read_screen") JsonObject(args + ("screenshot" to JsonPrimitive(false))) else args
        val ctx = object : ToolContext {
            override val taskId: String = s.runId
            override suspend fun confirm(action: String): Boolean = false
        }
        val trust = RunTrust({ userWords }, s.taint)
        // "Show me how" teaches instead of acting: the user taps each step themselves, until they say "just do it".
        s.guide.on = GuideIntent.modeAfter(userWords, s.guide.on)
        GuideGate.refusal(name, tool, callArgs).takeIf { s.guide.on }?.let { return ToolResult.error(it) }
        ToolGate.admit(name, tool, callArgs, ctx, trust) { "$name($callArgs)" }?.let { declined ->
            return ToolResult.error("This needs the user's OK, so it did not run. Tell the user to do this step themselves. ${declined.text}")
        }
        // Held until the session ends; another ATOM task using the phone right now is not interrupted.
        if (tool.usesPhoneUi && withTimeoutOrNull(LEASE_WAIT_MS) { graph.tasks.lease.acquire(s.runId) } == null) {
            return ToolResult.error("ATOM is doing another task on the phone right now. Tell the user to wait for it to finish or stop it.")
        }
        val result = try {
            withTimeout(tool.timeoutMs ?: TIMEOUT_MS) { withContext(trust + s.guide) { tool.run(callArgs, ctx) } }
        } catch (e: TimeoutCancellationException) {
            ToolResult.error("$name timed out.")
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            ToolResult.error("$name failed: ${e.message ?: e.javaClass.simpleName}")
        }
        s.taint.record(name, mcp = false, result)
        return result
    }

    override suspend fun chatProvider(): String? = when (val s = graph.settings.current().selection) {
        is EngineSelection.Cloud -> s.providerId
        is EngineSelection.Local -> "on-device"
        null -> null
    }

    override suspend fun foregroundApp(): String? {
        val pkg = Accessibility.foregroundPackage() ?: return null
        if (pkg == context.packageName || AppRules.hidden(pkg)) return null
        val pm = context.packageManager
        return runCatching { pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString() }.getOrNull()
            ?.takeIf { it.isNotBlank() }
    }

    override fun ended() {
        // A show-me step still on screen goes with the session.
        atom.ui.feature.GuideMarks.interrupt()
        val s = session ?: return
        session = null
        graph.tasks.lease.release(s.runId)
        atom.ui.feature.PhonePace.end(s.runId)
        Accessibility.setLiveActive(false)
    }

    override fun screenIntent(context: Context): Intent = MainActivity.routeIntent(context, VoiceRoutes.LIVE)

    override fun startIntent(context: Context): Intent = MainActivity.routeIntent(context, VoiceRoutes.LIVE_START)

    private suspend fun start(): Session {
        val tools = DeviceTools.create(context, graph.shell())
            .filter { it.spec.name in LIVE_TOOLS && ToolSwitches.isToolOn(it.spec.name) }
            .distinctBy { it.spec.name }
            .associateBy { it.spec.name }
        // Everything on screen is text from outside: it may not open new addresses or keep notes by itself.
        val taint = Taint().apply { readOutside("the screen (Live)") }
        // Phone control watches for the screen settling only while a task runs; Live is one.
        Accessibility.setLiveActive(true)
        val runId = "live-" + UUID.randomUUID()
        // The user is talking and waiting: short settle waits, a quick pointer, and each action returns the screen.
        atom.ui.feature.PhonePace.startQuick(runId)
        return Session(runId, taint, tools).also { session = it }
    }

    private companion object {
        const val TIMEOUT_MS = 45_000L
        const val LEASE_WAIT_MS = 8_000L

        /** Working the phone by hand, plus the one-step actions; no shell, files or settings changes. */
        val LIVE_TOOLS = setOf(
            "read_screen", "tap", "long_press", "type_text", "paste_text", "scroll", "swipe", "global_action",
            "press_key", "open_app", "list_apps", "wait", "send_message", "phone_call", "navigate", "open_url",
            "add_contact", "compose_email", "share_to_app", GuideGate.TOOL,
        )
    }
}
