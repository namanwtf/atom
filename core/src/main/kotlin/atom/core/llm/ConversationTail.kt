package atom.core.llm

/**
 * For an on-device engine that keeps its last conversation open between requests: whether a new request only adds to
 * it, so the engine can send just the new messages instead of reading the whole prompt again.
 *
 * An agent's next step repeats the previous request, then the model's own reply, then the tool results (and any notes)
 * that came after it. The reply comes back as the agent stored it, which is close to but not always exactly what the
 * model wrote, so it is compared loosely: the same words outside the tool calls, and the same tools in the same order.
 */
object ConversationTail {

    /**
     * The messages [request] adds after the [held] messages and the model's [reply] to them, or null when it does not
     * continue that conversation: an earlier message changed, the reply differs, or nothing new comes from the user's
     * side. All three lists hold the conversation without its system message.
     */
    fun after(held: List<ChatMessage>, reply: String, request: List<ChatMessage>): List<ChatMessage>? {
        if (held.isEmpty() || request.size <= held.size + 1) return null
        for (i in held.indices) if (request[i] != held[i]) return null
        val answer = request[held.size]
        if (answer.role != Role.Assistant || !sameReply(reply, answer)) return null
        val tail = request.subList(held.size + 1, request.size)
        if (tail.any { it.role != Role.User && it.role != Role.Tool }) return null
        return tail.toList()
    }

    /** Whether the stored assistant [message] is the reply the model wrote as [raw]. */
    fun sameReply(raw: String, message: ChatMessage): Boolean {
        // A model that went on to write a tool result itself has an invented result in its memory: start again.
        if (raw.contains(RESULT_TAG)) return false
        val stored = message.text
        if (words(outside(raw)) != words(outside(stored))) return false
        return names(raw) == names(stored) + message.toolCalls.map { it.name }
    }

    private const val RESULT_TAG = "<tool_result"
    private val CALL = Regex("<tool_call>(.*?)(?:</tool_call>|$)", RegexOption.DOT_MATCHES_ALL)
    private val NAME = Regex("\"name\"\\s*:\\s*\"([^\"]+)\"")
    private val SPACE = Regex("\\s+")

    private fun outside(text: String) = CALL.replace(text, " ")

    private fun words(text: String) = text.replace(SPACE, " ").trim()

    private fun names(text: String) = CALL.findAll(text).map { NAME.find(it.groupValues[1])?.groupValues?.get(1).orEmpty() }.toList()
}
