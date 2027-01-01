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
    /** Not steps learned before: the one web address the request gives, opened before the model's first call. */
    val page: Boolean = false,
    /** Not steps learned before: the message the user already approved word for word, sent before the model's first call. */
    val sent: Boolean = false,
) {
    /** What the model is told after the steps ran ([done]: each step's wording, marked when it did not work). */
    fun noteAfter(done: List<String>): String =
        if (page) {
            pageNote(done.firstOrNull().orEmpty())
        } else if (sent) {
            sendNote(done.firstOrNull().orEmpty())
        } else if (opening) {
            // A step that did not work is tried again by the model, so it comes first in what is left.
            val failed = done.lastOrNull()?.endsWith(" (this one did not work)") == true
            val left = steps.drop(if (failed) done.size - 1 else done.size).map { it.second } + rest
            openingNote(done, if (failed && done.size == 1) emptyList() else left)
        } else {
            note(done, steps.size, steps.drop(done.size).map { it.second } + rest)
        }

    /**
     * ATOM's own answer when the replayed steps were the whole request and each one worked, so no model call is needed
     * after them; null otherwise (the model answers, or takes over). Only for a request that was just "open <app>":
     * the app is in front and that was all it asked, so a model turn (minutes with a small model on a phone) would only
     * say so. [done] as in [noteAfter].
     */
    fun answerAfter(done: List<String>): String? {
        if (!opening || rest.isNotEmpty() || steps.size != 1 || done.size != 1) return null
        val step = done.single()
        if (!step.startsWith(OPENED) || step.endsWith(FAILED)) return null
        val app = step.removePrefix(OPENED).trim()
        return if (app.isEmpty()) null else "$app is open."
    }

    /**
     * Whether step [result] worked well enough to go on. A page's text is someone else's words, so only an error
     * counts against it there; an action's result is read for its outcome ([worked]).
     */
    fun stepWorked(result: ToolResult, before: String? = null): Boolean = if (page) !result.isError else worked(result, before)

    companion object {
        /** At most this many steps run without the model. */
        const val MAX_STEPS = 8

        private val OPEN = Regex("""^open the app (.+)$""")
        private val TAP = Regex("""^tap "(.+)"$""")
        private val PRESS = Regex("""^press (back|home)$""")
        private val TAP_BLANK = Regex("""^tap \{(\d+)\}$""")
        private val TYPE_BLANK = Regex("""^type \{(\d+)\}(, then press Enter)?$""")
        private val BLANK = Regex("""\{(\d+)\}""")

        /**
         * The replayable start of [steps] (the wording [atom.app.agent.LearnedSteps] keeps), as tool calls with ids new
         * in the conversation ([taken]); null when not even the first step can be replayed. With [values], a step with
         * a blank ("type {2}", "tap {1}") runs with what the new request gives for it: the text is typed into the field
         * that has the focus, only right after a replayed tap (which put it there), and the item is tapped by its text.
         */
        fun of(steps: List<String>, taken: Set<String> = emptySet(), values: Map<Int, String> = emptyMap()): Replay? {
            val ids = taken.toMutableSet()
            val out = ArrayList<Pair<ToolCall, String>>()
            for (step in steps) {
                if (out.size >= MAX_STEPS) break
                val (name, callArgs) = call(step, values) ?: break
                // Text goes into the field that has the focus, so only right after a tap that gave a field the focus.
                if (name == "type_text" && out.lastOrNull()?.first?.name != "tap") break
                if (callArgs.values.any { it.isString && it.content.isBlank() }) break
                val id = ToolCallIds.fresh(ids).also { ids += it }
                out += ToolCall(id, name, JsonObject(callArgs).toString()) to readable(step, values)
            }
            return if (out.isEmpty()) null else Replay(out, steps.drop(out.size).map { readable(it, values) })
        }

        /** The tool call [step] stands for, with [values] in its blanks; null when it cannot run without the model. */
        private fun call(step: String, values: Map<Int, String>): Pair<String, Map<String, JsonPrimitive>>? {
            OPEN.find(step)?.let { return "open_app" to mapOf("app" to JsonPrimitive(it.groupValues[1].trim())) }
            TAP.find(step)?.let { return "tap" to mapOf("id" to JsonPrimitive(it.groupValues[1].trim())) }
            PRESS.find(step)?.let { return "global_action" to mapOf("action" to JsonPrimitive(it.groupValues[1])) }
            TAP_BLANK.find(step)?.let { m ->
                val v = values[m.groupValues[1].toInt()] ?: return null
                return "tap" to mapOf("id" to JsonPrimitive(v))
            }
            TYPE_BLANK.find(step)?.let { m ->
                val v = values[m.groupValues[1].toInt()] ?: return null
                val enter = if (m.groupValues[2].isNotEmpty()) mapOf("submit" to JsonPrimitive(true)) else emptyMap()
                return "type_text" to mapOf("text" to JsonPrimitive(v)) + enter
            }
            return null
        }

        /** [step] as the model reads it: a blank shows what fills it ("type \"Packing\""), or a plain wording without one. */
        fun readable(step: String, values: Map<Int, String> = emptyMap()): String {
            TYPE_BLANK.find(step)?.let { m ->
                val v = values[m.groupValues[1].toInt()]
                return (if (v == null) "type the text" else "type \"$v\"") + m.groupValues[2]
            }
            TAP_BLANK.find(step)?.let { m -> return values[m.groupValues[1].toInt()]?.let { "tap \"$it\"" } ?: "tap the item named in the request" }
            return BLANK.replace(step) { m -> values[m.groupValues[1].toInt()] ?: "the one named in the request" }
        }

        /**
         * The request starts by opening [app] ("Open the Settings app and tap Network & internet"): ATOM opens it
         * itself, then taps what [left] names by its text ([OpenFirst.taps]), so the model's first call is already
         * about what is left. A tap goes through the tap tool like the model's own (a tap that would pay, delete or
         * post still asks the user first), and the steps stop at the first one not seen to work.
         */
        fun opening(app: String, taken: Set<String> = emptySet(), left: String = ""): Replay? {
            if (app.isBlank()) return null
            val ids = taken.toMutableSet()
            fun call(name: String, key: String, value: String) =
                ToolCall(ToolCallIds.fresh(ids).also { ids += it }, name, JsonObject(mapOf(key to JsonPrimitive(value))).toString())
            val (taps, after) = OpenFirst.taps(left)
            val steps = listOf(call("open_app", "app", app) to "open the app $app") +
                taps.map { call("tap", "id", it) to "tap \"$it\"" }
            return Replay(steps, rest = listOfNotNull(after.trim().ifEmpty { null }), opening = true)
        }

        /**
         * What the model is told after the opening steps ran: [done] as in [note], [next] the steps that did not run
         * (a failed one first) and what the request asks after them.
         */
        fun openingNote(done: List<String>, next: List<String> = emptyList()): String {
            val app = done.firstOrNull().orEmpty().removePrefix("open the app ").removeSuffix(FAILED)
            if (done.firstOrNull().orEmpty().endsWith(FAILED)) {
                return "[ATOM tried to open $app first for this request, without asking you, and it did not work; the " +
                    "result above says why. Finish the request another way; check the result before you answer.]"
            }
            val taps = done.drop(1)
            val did = "ATOM opened $app" + (if (taps.isEmpty()) "" else " and then did: " + taps.joinToString("; ")) +
                " for this request, without asking you"
            val left = next.joinToString(", then ") { it.replace(TAP_WORDING, "tap $1") }
            return when {
                left.isBlank() ->
                    "[$did. That was the whole request. Each result above shows what happened: if the screen shows it " +
                        "is done, answer now in one sentence and do nothing more.]"
                else ->
                    "[$did; the result above shows the screen now. Still to do: \"$left\". Do it now with tool calls " +
                        "(tap an element by its text, or call read_screen to see the screen first); do not answer before " +
                        "it is done, and check the result before you answer.]"
            }
        }

        /**
         * The request gives one web address ([OpenFirst.url]): ATOM opens it itself with [tool] (the agent browser's
         * browser_open, or read_page), so the model starts from the page instead of searching the web for it.
         */
        fun page(tool: String, url: String, taken: Set<String> = emptySet()): Replay? {
            if (tool.isBlank() || url.isBlank()) return null
            val id = ToolCallIds.fresh(taken)
            val call = ToolCall(id, tool, JsonObject(mapOf("url" to JsonPrimitive(url))).toString())
            return Replay(listOf(call to "$PAGE$url"), page = true)
        }

        /** What the model is told after ATOM opened the request's web address ([step]: its wording, as in [note]). */
        fun pageNote(step: String): String {
            val url = step.removePrefix(PAGE).removeSuffix(FAILED)
            return if (step.endsWith(FAILED)) {
                "[ATOM tried to open $url first for this request, without asking you, and it did not work; the result " +
                    "above says why. Finish the request another way; check the result before you answer.]"
            } else {
                "[ATOM opened $url for this request, without asking you; the result above is that page. Finish the request " +
                    "from it: answer from the page, or take the next step the request asks for on it. Do not search the " +
                    "web for this page or open it again.]"
            }
        }

        /**
         * The user already read and approved [args]' message word for word, for exactly that person (a nudge answered
         * in the user's journal app): ATOM sends it itself with [tool], through the same gate as a step the model
         * chose, so a small model cannot change the text, the person or the app on the way.
         */
        fun sending(tool: String, args: JsonObject, wording: String, taken: Set<String> = emptySet()): Replay? {
            if (tool.isBlank() || args.isEmpty()) return null
            val call = ToolCall(ToolCallIds.fresh(taken), tool, args.toString())
            return Replay(listOf(call to "$SEND$wording"), sent = true)
        }

        /** What the model is told after ATOM sent the approved message ([step]: its wording, as in [note]). */
        fun sendNote(step: String): String {
            val what = step.removePrefix(SEND).removeSuffix(FAILED)
            return if (step.endsWith(FAILED)) {
                "[ATOM tried to send $what for this request, the exact text you approved, and it did not work; the result " +
                    "above says why. Try once more with the same tool, exactly the same text and the same person, then " +
                    "answer in one sentence how it went.]"
            } else {
                "[ATOM sent $what for this request, the exact text you approved; the result above shows it went out. " +
                    "The request is done: answer now in one sentence that it was sent, and do nothing more.]"
            }
        }

        private const val OPENED = "open the app "
        private const val SEND = "send "
        private const val PAGE = "open the page "
        private const val FAILED = " (this one did not work)"
        private val TAP_WORDING = Regex("""^tap "(.+)"(?: \(this one did not work\))?$""")

        /** How many more times a step whose element is not on screen yet is tried, the n-th after n × [RETRY_WAIT_MS]. */
        const val RETRIES = 2
        const val RETRY_WAIT_MS = 1_500L

        /**
         * A step that failed only because the screen is not ready for it yet: its element is not (or no longer) on the
         * screen it read ([idsOutOfDate]), or the text field a new screen puts the cursor in has not got it yet. Worth
         * a retry.
         */
        fun notOnScreenYet(result: ToolResult): Boolean =
            idsOutOfDate(result) || (result.isError && "No text field is focused" in result.text)

        /** A step that failed because the element id it used is not on the latest screen read. */
        fun idsOutOfDate(result: ToolResult): Boolean =
            result.isError && ("Unknown element id" in result.text || "is stale" in result.text)

        /**
         * Whether a replayed step worked well enough to go on with the next: no error, and not seen to fail. A step
         * left unconfirmed (the screen was still moving when it was checked) still counts when the app in front is a
         * different one from [before], the app in front after the step before it: opening a new screen is the effect.
         */
        fun worked(result: ToolResult, before: String? = null): Boolean {
            if (result.isError) return false
            val outcome = result.outcome ?: Verification.infer(result)
            if (outcome == ActionOutcome.Failed) return false
            if (outcome != ActionOutcome.Unconfirmed) return true
            val after = foreground(result.text)
            return before != null && after != null && after != before
        }

        private val FOREGROUND = Regex("""foreground: ([A-Za-z0-9_.]+)""")

        /** The app in front after a step, as a screen tool's result names it ("foreground: com.android.settings"). */
        fun foreground(text: String): String? = FOREGROUND.findAll(text).lastOrNull()?.groupValues?.get(1)?.trimEnd('.')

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
