package atom.core.agent

import atom.core.llm.ToolCall
import atom.core.llm.ToolCallIds
import atom.core.tool.ActionOutcome
import atom.core.tool.ToolResult
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * Steps that worked for this request before, to run again without asking the model for each one ([Agent.run]).
 * Only steps that need nothing from the new request are replayed: open an app by name, tap an element by the text
 * it showed, press back or home. Replay stops at the first other step (typing, a contact or song named in the
 * request, scrolling), and at the first step that fails or is not seen to work; the model takes over from there.
 * Pure, so it is unit-tested.
 */
class Replay(
    val steps: List<Pair<ToolCall, String>>,
    /** The steps that came after the replayable ones last time, for the model to follow ("type the text"...). */
    val rest: List<String> = emptyList(),
    /** Not steps learned before: the app the request starts by naming, opened before the model's first call. */
    val opening: Boolean = false,
) {
    /** What the model is told after the steps ran ([done]: each step's wording, marked when it did not work). */
    fun noteAfter(done: List<String>): String =
        if (opening) openingNote(done) else note(done, steps.size, steps.drop(done.size).map { it.second } + rest)

    companion object {
        /** At most this many steps run without the model. */
        const val MAX_STEPS = 8

        private val OPEN = Regex("""^open the app (.+)$""")
        private val TAP = Regex("""^tap "(.+)"$""")
        private val PRESS = Regex("""^press (back|home)$""")

        /**
         * The replayable start of [steps] (the wording [atom.app.agent.LearnedSteps] keeps), as tool calls with ids new
         * in the conversation ([taken]); null when not even the first step can be replayed.
         */
        fun of(steps: List<String>, taken: Set<String> = emptySet()): Replay? {
            val ids = taken.toMutableSet()
            val out = ArrayList<Pair<ToolCall, String>>()
            for (step in steps) {
                if (out.size >= MAX_STEPS) break
                val (name, args) = OPEN.find(step)?.let { "open_app" to mapOf("app" to it.groupValues[1].trim()) }
                    ?: TAP.find(step)?.let { "tap" to mapOf("id" to it.groupValues[1].trim()) }
                    ?: PRESS.find(step)?.let { "global_action" to mapOf("action" to it.groupValues[1]) }
                    ?: break
                if (args.values.any { it.isBlank() }) break
                val id = ToolCallIds.fresh(ids).also { ids += it }
                val json = JsonObject(args.mapValues { JsonPrimitive(it.value) }).toString()
                out += ToolCall(id, name, json) to step
            }
            return if (out.isEmpty()) null else Replay(out, steps.drop(out.size))
        }

        /**
         * The request starts by opening [app] ("Open the Settings app and tap Network & internet"): ATOM opens it
         * itself, so the model's first call is already about the rest of the request.
         */
        fun opening(app: String, taken: Set<String> = emptySet()): Replay? {
            if (app.isBlank()) return null
            val call = ToolCall(ToolCallIds.fresh(taken), "open_app", JsonObject(mapOf("app" to JsonPrimitive(app))).toString())
            return Replay(listOf(call to "open the app $app"), opening = true)
        }

        fun openingNote(done: List<String>): String {
            val step = done.firstOrNull().orEmpty()
            val app = step.removePrefix("open the app ").removeSuffix(" (this one did not work)")
            return if (step.endsWith("did not work)")) {
                "[ATOM tried to open $app first for this request, without asking you, and it did not work; the result " +
                    "above says why. Go on and finish the request another way; check the result before you answer.]"
            } else {
                "[ATOM opened $app first for this request, without asking you; the result above shows the screen now. " +
                    "If that was the whole request, answer in a sentence. Otherwise go on from there and finish the " +
                    "request; check the result before you answer.]"
            }
        }

        /** Whether a replayed step worked well enough to go on with the next: no error, and not seen to fail. */
        fun worked(result: ToolResult): Boolean {
            if (result.isError) return false
            val outcome = result.outcome ?: Verification.infer(result)
            return outcome != ActionOutcome.Unconfirmed && outcome != ActionOutcome.Failed
        }

        /** What the model is told after the replay: what was done and that it goes on from there. */
        fun note(done: List<String>, planned: Int, next: List<String> = emptyList()): String {
            val stopped = done.size < planned || done.last().endsWith("did not work)")
            // Every step that worked last time ran and worked: the request is most likely done already. A model told
            // only to "go on" keeps tapping into the app and changes things nobody asked for.
            val all = !stopped && next.isEmpty()
            return "[ATOM repeated steps that worked for this request before, without asking you: " + done.joinToString("; ") +
                ". " + (if (stopped) "It stopped there. " else "") +
                (if (next.isNotEmpty()) "Last time the steps went on: " + next.joinToString("; ") + "; the app may look different now. " else "") +
                "Each result above shows what happened. " +
                if (all) {
                    "These were all the steps that worked last time. If the screen shows the request is done, answer now " +
                        "in a sentence and do nothing more; never go further into the app or change anything not asked for. " +
                        "Only if something is missing, do just that.]"
                } else {
                    "Go on from where the phone is now and finish the request; check the result before you answer.]"
                }
        }
    }
}
