package atom.core.agent

import atom.core.llm.ToolCall
import atom.core.tool.Risk
import atom.core.tool.Tool
import atom.core.tool.ToolResult
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * A small model can write one reply with dozens of calls: "delete the last task, list the tasks" over and over, each
 * getting the same "No such task" (a phone test waited out its time limit on that). [LoopGuard] only looks between
 * steps, so it never saw it. This counts every call in the run by its tool and arguments (JSON with its keys sorted):
 * - once the same call has had the same result [noteAt] times, it is not run again; the model gets [note] instead,
 *   with the step it was told to take ([hint]) when one is pending;
 * - when the model makes it again in a later reply, after it could read that note, the run ends with [answer], which
 *   says what was tried and that it did not work, instead of running on to the time limit.
 * Calls alternating in turn (A, B, A, B) count the same way, each on its own. A different result starts the count of
 * that call again. Waiting and screen calls are not counted: the screen and time change between them, and a move on
 * the screen or a wait starts every count again. Pure, so it is unit-tested.
 */
internal class RepeatedCalls(private val noteAt: Int = NOTE_AT) {
    sealed interface Decision {
        data object Run : Decision

        /** Not run: [note] is the call's result. */
        data class Skip(val note: String) : Decision

        /** Not run, and the run ends with [answer]. */
        data class Stop(val answer: String) : Decision
    }

    private class Seen(val result: String, val shown: String, var times: Int, var notedIn: Int? = null)

    private val seen = LinkedHashMap<String, Seen>()
    private var reply = 0

    /** The step a tool result told the model to take ("Call scheduled_task_create now with these arguments: …"). */
    private var hint: Pair<String, String>? = null

    /** A new model reply begins; the calls in it come after any note given in earlier ones. */
    fun nextReply() {
        reply++
    }

    fun before(call: ToolCall, tool: Tool?): Decision {
        if (!counted(call, tool)) return Decision.Run
        val s = seen[key(call)]?.takeIf { it.times >= noteAt } ?: return Decision.Run
        val noted = s.notedIn
        if (noted != null && noted < reply) return Decision.Stop(answer())
        if (noted == null) s.notedIn = reply
        return Decision.Skip(note(call.name))
    }

    fun after(call: ToolCall, tool: Tool?, result: ToolResult) {
        hint?.let { (name, _) -> if (call.name == name) hint = null }
        // Only ATOM's own redirect, which a tool returns as an error; never text a result merely shows.
        if (result.isError) HINT.find(result.text)?.let { m -> hint = m.groupValues[1] to m.value.trim().take(MAX_HINT) }
        if (waits(call) || (tool != null && tool.risk != Risk.Read && tool.usesPhoneUi)) {
            seen.clear()
            return
        }
        if (!counted(call, tool)) return
        val k = key(call)
        val d = digest(result)
        val s = seen[k]
        if (s != null && s.result == d) {
            s.times++
        } else {
            seen[k] = Seen(d, result.text.lineSequence().firstOrNull { it.isNotBlank() }?.trim()?.take(SHOWN).orEmpty(), 1)
        }
    }

    private fun counted(call: ToolCall, tool: Tool?): Boolean = !waits(call) && tool?.usesPhoneUi != true

    fun note(name: String): String =
        "You already called $name with these arguments $noteAt times and got the same result. Do something different, " +
            "or finish and tell the user what is blocking you." + (hint?.let { (_, text) -> " The step you were told to take: $text" }.orEmpty())

    /** The run's end: each call that kept coming back the same, how often, and what it said. */
    fun answer(): String {
        val repeated = seen.entries.filter { it.value.times >= noteAt }
        val tried = repeated.joinToString("; ") { (k, s) ->
            val name = k.substringBefore(':')
            "$name ran ${s.times} times with the same arguments" + (if (s.shown.isEmpty()) "" else ", and each time it said \"${s.shown}\"")
        }
        val pending = hint?.let { (name, _) -> " The step that was still needed, $name, was not done." }.orEmpty()
        return "I couldn't finish this. I kept repeating the same step without getting anywhere: $tried. " +
            "It didn't work, so I stopped.$pending"
    }

    companion object {
        const val NOTE_AT = 3
        private const val SHOWN = 120
        private val json = Json { ignoreUnknownKeys = true }
        private const val MAX_HINT = 600
        private val HINT = Regex("""\bCall ([a-z_][a-z0-9_]*) now with these arguments: .*""", RegexOption.DOT_MATCHES_ALL)

        /** A call that waits for time to pass: wait, browser_wait, and terminal reads that block (wait_s above 0). */
        fun waits(c: ToolCall): Boolean = when (c.name) {
            "wait", "browser_wait" -> true
            "terminal_session_read" -> Regex(""""wait_s"\s*:\s*([0-9]+)""").find(c.argumentsJson)?.groupValues?.get(1)?.toLongOrNull()?.let { it > 0 } == true
            else -> false
        }

        /** The tool and its arguments, with object keys sorted and spacing dropped, so the same call reads the same. */
        fun key(c: ToolCall): String {
            val args = runCatching { canonical(json.parseToJsonElement(c.argumentsJson.ifBlank { "{}" })) }
                .getOrElse { c.argumentsJson.filterNot(Char::isWhitespace) }
            return c.name + ":" + args
        }

        private fun canonical(e: JsonElement): String = when (e) {
            is JsonObject -> e.entries.sortedBy { it.key }.joinToString(",", "{", "}") { (k, v) -> JsonPrimitive(k).toString() + ":" + canonical(v) }
            is JsonArray -> e.joinToString(",", "[", "]") { canonical(it) }
            else -> e.toString()
        }

        private fun digest(r: ToolResult): String =
            "${r.isError}:${r.text.hashCode()}:${r.text.length}:" + r.images.joinToString(",") { it.hashCode().toString() }
    }
}
