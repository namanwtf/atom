package atom.app.linked

import android.content.Context
import atom.app.graph
import atom.core.llm.ToolSpec
import atom.core.tool.Risk
import atom.core.tool.Tool
import atom.core.tool.ToolContext
import atom.core.tool.ToolResult
import atom.ui.feature.RunSource
import atom.ui.feature.TurnContext
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put

/**
 * A whole task for ATOM on this phone, asked from a linked computer: "text Maya I'm running late", "what did the bank
 * text me". The phone's own agent does it, with phone control, its checks and its stop before paying, deleting or
 * posting; the task appears in the phone's chat list like any other. A question the run asks goes to the computer the
 * user is at ([ToolContext.confirm]); it can also be answered on the phone.
 */
internal class PhoneTaskTool(private val app: Context, private val computerName: () -> String) : Tool {
    override val spec = ToolSpec(
        name = NAME,
        description = "Ask ATOM on the phone to do a task with the phone and its apps: send a text or a chat message, " +
            "call someone, read or change something in an app. Give the whole request in plain words, with names and " +
            "the exact message to send. Returns what ATOM on the phone did.",
        parameters = buildJsonObject {
            put("type", "object")
            put("properties", buildJsonObject {
                put("request", buildJsonObject {
                    put("type", "string")
                    put("description", "The task, in plain words, e.g. \"Text Maya on WhatsApp: running 10 minutes late\".")
                })
            })
            put("required", buildJsonArray { add(JsonPrimitive("request")) })
        },
    )
    override val risk = Risk.Act
    override val timeoutMs: Long = WAIT_MS + 30_000

    override suspend fun run(args: JsonObject, ctx: ToolContext): ToolResult {
        val request = (args["request"] as? JsonPrimitive)?.contentOrNull?.trim()?.take(MAX_REQUEST)
        if (request.isNullOrEmpty()) return ToolResult.error("Say what the phone should do in \"request\".")
        val from = computerName()
        val tasks = app.graph.tasks
        val context = TurnContext(
            text = "This task was asked from the linked computer \"$from\". The person is at that computer, not looking at the phone.",
            imageJpeg = null,
            note = "From $from",
            source = from,
        )
        val id = tasks.start(request, RunSource.Chat, context)
            ?: return ToolResult.error("ATOM on the phone could not start the task: no AI is chosen there, or it cannot run now.")
        val asked = HashSet<Long>()
        val questions = Job()
        val end = try {
            coroutineScope {
                withTimeoutOrNull(WAIT_MS) {
                    tasks.liveRuns.map { it[id] }.first { run ->
                        val p = run?.pending
                        if (p != null && !p.parked && asked.add(p.id)) {
                            launch(questions) { tasks.answer(p.id, ctx.confirm("ATOM on the phone asks: ${p.action}")) }
                        }
                        run != null && !run.active && run.outcome != null
                    }
                }.also { questions.cancel() }
            }
        } finally {
            questions.cancel()
        }
        if (end == null) return ToolResult("The task is still running on the phone; it shows in ATOM's chat list there.", sensitive = true)
        val text = end.finalText?.takeIf { it.isNotBlank() } ?: end.error ?: "The task ended without an answer."
        return ToolResult("Outcome: ${end.outcome?.name ?: "unknown"}. $text", isError = end.outcome?.name == "Failed", sensitive = true)
    }

    companion object {
        const val NAME = "phone_task"
        const val WAIT_MS = 10 * 60_000L
        private const val MAX_REQUEST = 4000
    }
}
