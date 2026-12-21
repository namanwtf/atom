package atom.core.llm

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.transformWhile
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject

/**
 * Gives tool use to engines without native function calling (most on-device models): tools are described
 * in the system prompt and calls are parsed out of `<tool_call>{...}</tool_call>` blocks while streaming.
 */
class PromptedToolEngine(private val inner: LlmEngine) : LlmEngine {
    override val id: String get() = inner.id
    override val capabilities: EngineCapabilities get() = inner.capabilities.copy(nativeToolCalls = true)

    override fun stream(request: LlmRequest): Flow<LlmEvent> {
        if (request.tools.isEmpty()) {
            // A request without tools (the step-limit wrap-up) can still carry earlier calls the inner engine
            // cannot read natively. A model that writes a <tool_call> anyway gets it dropped, never shown as text:
            // nothing runs after the limit.
            val plain = if (hasToolTurns(request.messages)) request.copy(messages = asPlainText(request.messages)) else request
            return scanned(plain, keepCalls = false)
        }
        return scanned(request.copy(messages = rewrite(request.messages, request.tools), tools = emptyList()), keepCalls = true)
    }

    private fun scanned(request: LlmRequest, keepCalls: Boolean): Flow<LlmEvent> = flow {
        val scanner = ToolCallScanner()
        var finish = FinishReason.Stop
        val pass = { e: LlmEvent -> keepCalls || e !is LlmEvent.ToolCallReady }
        // Small models often go on to write the tool's result themselves after a call; generation stops there,
        // so the invented result is neither shown nor kept.
        inner.stream(request).transformWhile { event ->
            when (event) {
                is LlmEvent.TextDelta -> scanner.feed(event.text).filter(pass).forEach { emit(it) }
                is LlmEvent.Finished -> finish = event.reason
                else -> emit(event)
            }
            !scanner.inventingResult
        }.collect { emit(it) }
        scanner.finish().filter(pass).forEach { emit(it) }
        emit(LlmEvent.Finished(if (keepCalls && scanner.callCount > 0) FinishReason.ToolCalls else finish))
    }

    /**
     * Where the tools were written for the conversation this engine last served: [base] in the system prompt, and
     * each tool loaded later ([Added]) at the end of the message that was last when it first came. An on-device engine
     * keeps its cache for the longest common prefix, so while the conversation only grows this layout stays put: a
     * tool group loaded mid-run (enable_tools), or a follow-up that preloads the groups the last run used, costs the
     * new tokens only instead of the whole conversation read again.
     */
    private class Layout(val system: String?, val base: List<ToolSpec>) {
        val added = ArrayList<Added>()

        /** Still right for [plain] and [tools]: same system prompt, every tool already written still offered as is. */
        fun fits(system: String?, plain: List<ChatMessage>, tools: List<ToolSpec>): Boolean {
            if (system != this.system) return false
            val offered = tools.associateBy { it.name }
            if ((base + added.flatMap { it.specs }).any { offered[it.name] != it }) return false
            return added.all { it.at < plain.size && plain[it.at].role == it.role && plain[it.at].text.hashCode() == it.key }
        }
    }

    private class Added(val at: Int, val role: Role, val key: Int, val specs: List<ToolSpec>)

    private var layout: Layout? = null

    @Synchronized
    private fun rewrite(messages: List<ChatMessage>, tools: List<ToolSpec>): List<ChatMessage> {
        val plain = asPlainText(messages)
        val system = plain.firstOrNull()?.takeIf { it.role == Role.System }?.text
        val l = layout?.takeIf { it.fits(system, plain, tools) } ?: Layout(system, tools).also { layout = it }
        val written = (l.base + l.added.flatMap { it.specs }).mapTo(HashSet()) { it.name }
        val fresh = tools.filter { it.name !in written }
        if (fresh.isNotEmpty()) {
            val at = plain.indexOfLast { it.role != Role.System }
            if (at < 0) {
                // Nothing to write them after: the layout starts again with every tool in the system prompt.
                return rewrite(messages, tools, Layout(system, tools).also { layout = it })
            }
            l.added += Added(at, plain[at].role, plain[at].text.hashCode(), fresh)
        }
        return rewrite(messages, tools, l)
    }

    private fun rewrite(messages: List<ChatMessage>, tools: List<ToolSpec>, l: Layout): List<ChatMessage> {
        val out = asPlainText(messages).toMutableList()
        for (a in l.added) {
            val m = out[a.at]
            val note = "\n\n" + PromptedTools.more(a.specs, compact)
            val textAt = m.parts.indexOfLast { it is ContentPart.Text }
            val parts = if (textAt < 0) m.parts + ContentPart.Text(note.trimStart()) else m.parts.mapIndexed { i, p ->
                if (i == textAt) (p as ContentPart.Text).copy(text = p.text + note) else p
            }
            out[a.at] = m.copy(parts = parts)
        }
        val instructions = PromptedTools.instructions(l.base, compact)
        return if (out.firstOrNull()?.role == Role.System) {
            out.also { it[0] = ChatMessage.system(it[0].text + "\n\n" + instructions) }
        } else {
            listOf(ChatMessage.system(instructions)) + out
        }
    }

    private val compact: Boolean get() = PromptedTools.compact(inner.capabilities.contextWindow)

    companion object {
        fun hasToolTurns(messages: List<ChatMessage>): Boolean = messages.any { it.role == Role.Tool || it.toolCalls.isNotEmpty() }

        /**
         * The conversation with tool calls and results written out as `<tool_call>` / `<tool_result>` text, for a
         * request that declares no tools. Other messages are unchanged.
         */
        fun asPlainText(messages: List<ChatMessage>): List<ChatMessage> = messages.map { msg ->
            when (msg.role) {
                Role.Assistant -> if (msg.toolCalls.isEmpty()) msg else ChatMessage.assistant(
                    msg.text + msg.toolCalls.joinToString("") { "\n<tool_call>" + encodeCall(it) + "</tool_call>" },
                )
                Role.Tool -> ChatMessage(
                    Role.User,
                    listOf(ContentPart.Text("<tool_result name=\"${msg.toolName}\">\n${msg.text}\n</tool_result>")) +
                        msg.parts.filterIsInstance<ContentPart.Image>(),
                )
                else -> msg
            }
        }

        private fun encodeCall(call: ToolCall): String {
            val args = runCatching { Json.parseToJsonElement(call.argumentsJson) }.getOrElse { JsonObject(emptyMap()) }
            return JsonObject(mapOf("name" to JsonPrimitive(call.name), "arguments" to args)).toString()
        }
    }

}

/** How [PromptedToolEngine] writes the tools into the prompt; the agent measures the same text for its budget. */
object PromptedTools {
    /** Windows up to this size get the compact tool list. */
    const val COMPACT_WINDOW = 4_096

    /**
     * A model with a small window (Qwen3 0.6B: 4096 tokens) gets each tool's arguments as one short line instead of
     * the full JSON schema with every argument's description: the core tools plus the browser group otherwise take
     * about 3000 of its 4096 tokens before the task, the history or a page are in the prompt.
     */
    fun compact(contextWindow: Int): Boolean = contextWindow in 1..COMPACT_WINDOW

    fun instructions(tools: List<ToolSpec>, compact: Boolean): String = buildString {
        appendLine("# Tools")
        appendLine("To use a tool, reply with one or more blocks exactly like:")
        appendLine("<tool_call>{\"name\": \"tool_name\", \"arguments\": {\"arg\": \"value\"}}</tool_call>")
        appendLine("Then stop and wait; the result arrives in a <tool_result> message. Never invent results.")
        appendLine("A tap, typing or scrolling changes the screen and its element ids, so send at most one of them per reply.")
        appendLine("When the task is done, answer normally without any <tool_call>.")
        appendLine()
        describe(tools, compact)
    }

    /** Tools loaded after the conversation began, written where they came in; called the same way as the others. */
    fun more(tools: List<ToolSpec>, compact: Boolean): String = buildString {
        appendLine("# More tools, loaded now")
        appendLine("Call these the same way, with a <tool_call> block.")
        appendLine()
        describe(tools, compact)
    }.trimEnd()

    private fun StringBuilder.describe(tools: List<ToolSpec>, compact: Boolean) {
        for (tool in tools) {
            appendLine("## ${tool.name}")
            appendLine(tool.description)
            if (compact) appendLine("Arguments: ${compactArguments(tool.parameters)}") else appendLine("Arguments schema: ${tool.parameters}")
            appendLine()
        }
    }

    /** `query (string, required), count (integer), mode (one of: a, b)`; "none" for a tool without arguments. */
    fun compactArguments(schema: JsonObject): String {
        val props = schema["properties"] as? JsonObject ?: return "none"
        if (props.isEmpty()) return "none"
        val required = (schema["required"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }.orEmpty().toSet()
        return props.entries.joinToString(", ") { (name, value) ->
            val prop = value as? JsonObject
            val type = (prop?.get("type") as? JsonPrimitive)?.contentOrNull ?: "any"
            val choices = (prop?.get("enum") as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
            val notes = listOfNotNull(
                choices?.takeIf { it.isNotEmpty() }?.let { "one of: " + it.joinToString(", ") } ?: type,
                "required".takeIf { name in required },
            )
            "$name (${notes.joinToString(", ")})"
        }
    }
}

/** Incremental parser that never shows a partial `<tool_call>` tag to the user. */
internal class ToolCallScanner {
    private val json = Json { isLenient = true; ignoreUnknownKeys = true }
    private val buffer = StringBuilder()
    private var inCall = false
    var callCount = 0
        private set

    /** True once the model, after a call, started writing a `<tool_result>` itself; everything from there is dropped. */
    var inventingResult = false
        private set

    fun feed(chunk: String): List<LlmEvent> {
        if (inventingResult) return emptyList()
        buffer.append(chunk)
        val out = mutableListOf<LlmEvent>()
        while (true) {
            if (!inCall) {
                val invented = if (callCount > 0) buffer.indexOf(RESULT) else -1
                val start = buffer.indexOf(OPEN)
                if (invented >= 0 && (start < 0 || invented < start)) {
                    if (invented > 0) out += LlmEvent.TextDelta(buffer.substring(0, invented))
                    buffer.clear()
                    inventingResult = true
                    return out
                }
                if (start >= 0) {
                    if (start > 0) out += LlmEvent.TextDelta(buffer.substring(0, start))
                    buffer.delete(0, start + OPEN.length)
                    inCall = true
                    continue
                }
                val safe = buffer.length - partialTagSuffix()
                if (safe > 0) {
                    out += LlmEvent.TextDelta(buffer.substring(0, safe))
                    buffer.delete(0, safe)
                }
                return out
            }
            val end = buffer.indexOf(CLOSE)
            if (end < 0) return out
            parse(buffer.substring(0, end))?.let { out += it }
            buffer.delete(0, end + CLOSE.length)
            inCall = false
        }
    }

    fun finish(): List<LlmEvent> {
        val rest = buffer.toString()
        buffer.clear()
        if (inCall) {
            inCall = false
            // Small models often forget the closing tag; accept a complete JSON object anyway.
            return listOfNotNull(parse(rest))
        }
        return if (rest.isEmpty()) emptyList() else listOf(LlmEvent.TextDelta(rest))
    }

    private fun partialTagSuffix(): Int {
        val tags = if (callCount > 0) listOf(OPEN, RESULT) else listOf(OPEN)
        for (len in minOf(maxOf(OPEN.length, RESULT.length) - 1, buffer.length) downTo 1) {
            val tail = buffer.substring(buffer.length - len)
            if (tags.any { it.length > len && it.startsWith(tail) }) return len
        }
        return 0
    }

    private fun parse(body: String): LlmEvent.ToolCallReady? {
        val obj = runCatching { json.parseToJsonElement(body.trim()).jsonObject }.getOrNull() ?: return null
        val name = (obj["name"] as? JsonPrimitive)?.content ?: return null
        val args = obj["arguments"] ?: obj["parameters"] ?: JsonObject(emptyMap())
        callCount++
        return LlmEvent.ToolCallReady(ToolCall(id = "call_$callCount", name = name, argumentsJson = args.toString()))
    }

    private companion object {
        const val OPEN = "<tool_call>"
        const val CLOSE = "</tool_call>"
        const val RESULT = "<tool_result"
    }
}
