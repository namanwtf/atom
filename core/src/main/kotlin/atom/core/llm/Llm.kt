package atom.core.llm

import kotlinx.coroutines.flow.Flow
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject

enum class Role { System, User, Assistant, Tool }

sealed interface ContentPart {
    /** [origin] says who wrote it; only [TextOrigin.User] text counts as the user's own words. */
    data class Text(val text: String, val origin: TextOrigin = TextOrigin.User) : ContentPart
    data class Image(val mimeType: String, val base64: String) : ContentPart
}

data class ToolCall(val id: String, val name: String, val argumentsJson: String)

/**
 * Search suggestions a provider attaches to a grounded answer (Gemini "Google Search suggestions"): the queries
 * the model searched for and, when the provider sends one, the ready-made HTML/CSS chip ([renderedContent]) that
 * the provider's terms ask apps to show under the answer, unmodified. Each query opens a web search when tapped.
 */
@Serializable
data class SearchSuggestions(
    val queries: List<String> = emptyList(),
    val renderedContent: String? = null,
) {
    val isEmpty: Boolean get() = queries.isEmpty() && renderedContent.isNullOrBlank()

    /** The web search link for [query], for UIs that draw their own chips. */
    fun searchUrl(query: String): String = "https://www.google.com/search?q=" + java.net.URLEncoder.encode(query, "UTF-8")
}

/** Who wrote a piece of text the model is shown. */
enum class TextOrigin {
    /** The user, or ATOM itself. */
    User,

    /**
     * Someone other than the user: what was on screen, a web page. The model sees it as data; it never counts as the
     * user's words (naming someone to contact, asking for something), see `atom.core.agent.OutsideText`.
     */
    Outside,

    /** Someone else's text that is also private, such as a notification the phone received. */
    OutsidePrivate,
}

data class ChatMessage(
    val role: Role,
    val parts: List<ContentPart>,
    val toolCalls: List<ToolCall> = emptyList(),
    val toolCallId: String? = null,
    val toolName: String? = null,
    /**
     * The model's own reasoning for an assistant turn, as stored with the conversation. Only wires that need it
     * back with a tool-call turn (DeepSeek and Kimi thinking, see `ChatReasoning.interleaved`) send it; everything
     * else ignores it.
     */
    val reasoning: String? = null,
    /**
     * A user-role message inside a turn rather than one that starts it: Atom's own nudges and notes, an earlier result
     * shown as text, and what the user sent to steer a run while it worked. Wires that tell the current turn from
     * earlier ones (thinking replay) look past it.
     */
    val midTurn: Boolean = false,
) {
    val text: String get() = parts.filterIsInstance<ContentPart.Text>().joinToString("") { it.text }

    /** The text without the parts someone else wrote ([TextOrigin.Outside]): for a user message, the user's own words. */
    val ownText: String get() = atom.core.agent.OutsideText.strip(
        parts.filterIsInstance<ContentPart.Text>().filter { it.origin == TextOrigin.User }.joinToString("") { it.text },
    )

    companion object {
        fun system(text: String) = ChatMessage(Role.System, listOf(ContentPart.Text(text)))
        fun user(text: String) = ChatMessage(Role.User, listOf(ContentPart.Text(text)))
        fun assistant(text: String, toolCalls: List<ToolCall> = emptyList()) =
            ChatMessage(Role.Assistant, if (text.isEmpty()) emptyList() else listOf(ContentPart.Text(text)), toolCalls)
        fun toolResult(call: ToolCall, parts: List<ContentPart>) =
            ChatMessage(Role.Tool, parts, toolCallId = call.id, toolName = call.name)
    }
}

/** [parameters] is a JSON Schema object describing the tool's arguments. */
data class ToolSpec(val name: String, val description: String, val parameters: JsonObject)

/** Requested thinking depth. A null effort means "model default"; [Off] asks the model not to think. */
enum class ReasoningEffort { Off, Low, Medium, High, XHigh, Max }

data class LlmRequest(
    val model: String,
    val messages: List<ChatMessage>,
    val tools: List<ToolSpec> = emptyList(),
    val maxOutputTokens: Int = 2048,
    val temperature: Double? = null,
    val reasoning: ReasoningEffort? = null,
    /**
     * Search the provider runs on its own (outside ATOM's tools, so no question can be asked) stays off: set once the
     * run has read private data, whose words a hosted search could carry off the phone.
     */
    val hostedToolsOff: Boolean = false,
)

enum class FinishReason { Stop, ToolCalls, Length, Cancelled }

sealed interface LlmEvent {
    data class TextDelta(val text: String) : LlmEvent
    data class ReasoningDelta(val text: String) : LlmEvent
    data class ToolCallReady(val call: ToolCall) : LlmEvent
    /** Cache figures are 0 when the provider does not report them. */
    data class Usage(
        val inputTokens: Int,
        val outputTokens: Int,
        val cacheReadTokens: Int = 0,
        val cacheWriteTokens: Int = 0,
    ) : LlmEvent
    data class Finished(val reason: FinishReason) : LlmEvent

    /** Grounding search suggestions for this response (at most one per response, before [Finished]). */
    data class Suggestions(val suggestions: SearchSuggestions) : LlmEvent

    /**
     * A tool the provider runs on its side (its own web search, code execution...) started or finished. Shown as
     * "Running Web search"; nothing is executed on the device.
     */
    data class HostedTool(val kind: HostedToolKind, val running: Boolean, val callId: String? = null) : LlmEvent
}

/** Tools a provider can run on its own servers during a response. */
enum class HostedToolKind {
    WebSearch,
    FileSearch,
    CodeExecution,
    ComputerUse,
    ImageGeneration,
    Mcp,
    ;

    companion object {
        /**
         * The kind for a provider's output-item or block type, e.g. "web_search_call" (OpenAI Responses) or
         * "server_tool_use" with name "web_search" (Anthropic). Null for anything that is not a hosted tool.
         */
        fun fromWireType(type: String?): HostedToolKind? = when (type?.lowercase()) {
            "web_search_call", "web_search", "web_search_preview", "google_search", "web_fetch" -> WebSearch
            "file_search_call", "file_search" -> FileSearch
            "code_interpreter_call", "code_interpreter", "code_execution", "code_execution_call" -> CodeExecution
            "computer_call", "computer_use", "computer_use_preview" -> ComputerUse
            "image_generation_call", "image_generation" -> ImageGeneration
            "mcp_call", "mcp_list_tools", "mcp_tool_use" -> Mcp
            else -> null
        }
    }
}

data class EngineCapabilities(
    val nativeToolCalls: Boolean,
    val vision: Boolean,
    val contextWindow: Int,
    val onDevice: Boolean,
    /**
     * The engine sends an assistant tool-call turn's [ChatMessage.reasoning] back to the model (DeepSeek and Kimi
     * thinking need it), so it counts against the context. False: reasoning is never sent and the history drops it.
     */
    val replaysReasoning: Boolean = false,
)

/**
 * One model backend. [stream] must be cold, cancellable, and end with exactly one [LlmEvent.Finished]
 * on success; failures surface as [LlmException].
 */
interface LlmEngine {
    val id: String
    val capabilities: EngineCapabilities
    fun stream(request: LlmRequest): Flow<LlmEvent>
}

/** Engines holding large native resources (on-device models) implement this so the runtime can free them. */
interface Releasable {
    suspend fun release()
}

open class LlmException(
    message: String,
    val retryable: Boolean,
    val statusCode: Int? = null,
    cause: Throwable? = null,
    /** How long the provider asked to wait before trying again (a Retry-After header on 429 or 503), when it did. */
    val retryAfterMs: Long? = null,
) : Exception(message, cause)
