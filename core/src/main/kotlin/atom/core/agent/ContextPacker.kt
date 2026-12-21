package atom.core.agent

import atom.core.llm.ChatMessage
import atom.core.llm.ContentPart
import atom.core.llm.Role
import atom.core.llm.ToolSpec

data class ContextPolicy(
    /**
     * A deliberate cap on the prompt in tokens (on-device, where every prompt token is prefill on the phone). Null
     * means "the model's own window": [AgentConfig] derives the budget from it, and from [UNKNOWN_WINDOW_BUDGET] when
     * the window is unknown. Never set a small cap for a cloud model with a known window: the history would be cut
     * and compacted long before the model is anywhere near full.
     */
    val budgetTokens: Int? = null,
    /**
     * Most recent steps whose tool results stay at full length (every result of one assistant turn counts as one
     * step); older ones are shrunk to a stub. The cloud values follow the model ([ModelLimits.policy]).
     */
    val keepFullToolResults: Int = ModelLimits.KEEP_FULL_STEPS,
    val maxToolResultChars: Int = ModelLimits.TOOL_RESULT_CHARS,
    val compactedToolResultChars: Int = ModelLimits.COMPACTED_CHARS,
    /**
     * How many steps at a time age out of [keepFullToolResults]. With 1 the oldest full result shrinks at every step,
     * which changes the prompt a few steps back each time, so an engine that reuses what it already read of the last
     * prompt (on-device) has to read those steps again. With more, results shrink in batches: between 0 and
     * `shrinkStride - 1` extra steps stay in full, and the start of the prompt only changes once every that many steps.
     */
    val shrinkStride: Int = 1,
    /** Screenshots are the most expensive input; only the newest few survive. */
    val keepImages: Int = 1,
    /**
     * On-device engines without native tool calling: the whole window that the messages, the tool descriptions
     * (written into the prompt) and the answer share. Each request's message budget is then what is left after the
     * tools that request offers ([AgentConfig.packingFor]), never more than [budgetTokens]. Null: no sharing.
     */
    val sharedWindow: Int? = null,
) {
    companion object {
        /** Room kept free in a [sharedWindow] for template tokens, the tool-format header and estimation error. */
        const val SHARED_MARGIN = 384

        /**
         * The messages should get at least this much of a [sharedWindow]; below it the agent first drops optional
         * tool groups, then shrinks the history down to [SHARED_FLOOR].
         */
        const val SHARED_MIN_BUDGET = 600

        /** The least the messages get in an over-full [sharedWindow]: the task and the newest step, shortened. */
        const val SHARED_FLOOR = 200

        /** Tool results are cut to this many characters in an over-full [sharedWindow]. */
        const val SHARED_FLOOR_RESULT_CHARS = 600

        /** Prompt budget when the model's window is unknown: generous enough for any current model, never tiny. */
        const val UNKNOWN_WINDOW_BUDGET = 64_000

        /**
         * What a prompt may use in a [window]-token model while leaving room for [maxOutputTokens] of answer
         * (providers count both against the window). Null window: [UNKNOWN_WINDOW_BUDGET].
         */
        fun promptBudget(window: Int?, maxOutputTokens: Int): Int {
            if (window == null || window <= 0) return UNKNOWN_WINDOW_BUDGET
            return (window - maxOutputTokens).coerceAtLeast(window / 2)
        }
    }
}

/**
 * Builds the message list actually sent to the model. The stored conversation is never mutated:
 * compaction is a view, so the user keeps the full record.
 */
object ContextPacker {
    private const val CHARS_PER_TOKEN = 4
    private const val IMAGE_TOKENS = 1_100

    fun pack(systemPrompt: String, convo: List<ChatMessage>, policy: ContextPolicy): List<ChatMessage> {
        val shrunk = shrinkToolResults(convo, policy)
        val imaged = limitImages(shrunk, policy.keepImages)
        val budget = policy.budgetTokens ?: ContextPolicy.UNKNOWN_WINDOW_BUDGET
        val fitted = dropOldestGroups(imaged, budget - estimate(systemPrompt))
        return listOf(ChatMessage.system(systemPrompt)) + fitted
    }

    /** Estimated prompt size after the cheap shrinking steps but before anything is dropped. */
    fun measure(systemPrompt: String, convo: List<ChatMessage>, policy: ContextPolicy): Int =
        estimate(systemPrompt) + limitImages(shrinkToolResults(convo, policy), policy.keepImages).sumOf(::estimate)

    fun estimate(text: String): Int = text.length / CHARS_PER_TOKEN + 1

    /** Rough tokens one tool declaration costs in every request (name, description and JSON schema). */
    fun estimateTool(spec: ToolSpec): Int = estimate(spec.name) + estimate(spec.description) + estimate(spec.parameters.toString()) + 8

    fun estimateTools(specs: List<ToolSpec>): Int = specs.sumOf { estimateTool(it) }

    /**
     * Rough tokens of one message as sent: its text and images, its tool calls, and the reasoning of a tool-call turn,
     * which the history carries only when the wire sends it back ([atom.core.llm.EngineCapabilities.replaysReasoning]).
     */
    fun estimate(message: ChatMessage): Int =
        message.parts.sumOf { if (it is ContentPart.Text) estimate(it.text) else IMAGE_TOKENS } +
            message.toolCalls.sumOf { estimate(it.argumentsJson) + estimate(it.name) } +
            (message.reasoning?.takeIf { message.toolCalls.isNotEmpty() && it.isNotBlank() }?.let(::estimate) ?: 0) + 4

    /**
     * The results of the newest [ContextPolicy.keepFullToolResults] steps stay in full (up to
     * [ContextPolicy.maxToolResultChars] each); older ones shrink. A step is every result of one assistant turn, so
     * calls made in parallel all stay in full together.
     */
    private fun shrinkToolResults(convo: List<ChatMessage>, policy: ContextPolicy): List<ChatMessage> {
        // Steps are numbered from the oldest, so a step keeps its number as the conversation grows.
        val stepOf = IntArray(convo.size)
        var steps = 0
        for (i in convo.indices) {
            if (convo[i].role != Role.Tool) continue
            if (i == 0 || convo[i - 1].role != Role.Tool) steps++
            stepOf[i] = steps
        }
        val keep = policy.keepFullToolResults.coerceAtLeast(0)
        val stride = policy.shrinkStride.coerceAtLeast(1)
        // Steps up to [shrunkThrough] are shrunk. It moves in whole strides, so it stays put between them.
        val shrunkThrough = if (steps <= keep) 0 else (steps - keep) / stride * stride
        return convo.mapIndexed { i, msg ->
            if (msg.role != Role.Tool) return@mapIndexed msg
            val limit = if (stepOf[i] > shrunkThrough) policy.maxToolResultChars else policy.compactedToolResultChars
            msg.copy(parts = msg.parts.map { part ->
                if (part is ContentPart.Text && part.text.length > limit) ContentPart.Text(trimResult(part.text, limit)) else part
            })
        }
    }

    /**
     * [text] cut to about [limit] characters. The start is kept, and so is a paging footer at the end ("Call again
     * with offset=…", "[page 2 of 5]"): it tells the model how to read on, so the middle goes instead.
     */
    fun trimResult(text: String, limit: Int): String {
        if (text.length <= limit) return text
        val lastBreak = text.trimEnd().lastIndexOf('\n')
        val footer = if (lastBreak >= 0) text.substring(lastBreak + 1).trim() else ""
        val keepFooter = footer.isNotEmpty() && footer.length <= limit / 3 && PAGING.containsMatchIn(footer)
        if (!keepFooter) return text.take(limit) + "\n…[${text.length - limit} chars trimmed]"
        val head = (limit - footer.length).coerceAtLeast(0)
        val cut = text.length - head - footer.length
        return text.take(head) + "\n…[$cut chars trimmed]…\n" + footer
    }

    private val PAGING = Regex(
        "offset\\s*=|call again|next page|page \\d+ of \\d+|more (lines|results|characters|chars)|continue (from|with|reading)|truncated",
        RegexOption.IGNORE_CASE,
    )

    private fun limitImages(convo: List<ChatMessage>, keep: Int): List<ChatMessage> {
        var kept = 0
        return convo.asReversed().map { msg ->
            if (msg.parts.none { it is ContentPart.Image }) return@map msg
            if (kept++ < keep) return@map msg
            msg.copy(parts = msg.parts.map { if (it is ContentPart.Image) ContentPart.Text("[earlier screenshot omitted]") else it })
        }.asReversed()
    }

    /**
     * Drops whole exchanges (an assistant message plus its tool results) oldest-first, never splitting a
     * tool call from its result, and always keeping the original task and the latest exchanges.
     */
    private fun dropOldestGroups(convo: List<ChatMessage>, budget: Int): List<ChatMessage> {
        if (convo.sumOf(::estimate) <= budget) return convo

        val anchor = convo.indexOfFirst { it.role == Role.User }
        val head = if (anchor >= 0) convo.subList(0, anchor + 1) else emptyList()
        val groups = groupExchanges(if (anchor >= 0) convo.subList(anchor + 1, convo.size) else convo)

        val minTail = 2
        var total = convo.sumOf(::estimate)
        var dropFrom = 0
        while (total > budget && groups.size - dropFrom > minTail) {
            total -= groups[dropFrom].sumOf(::estimate)
            dropFrom++
        }
        if (dropFrom == 0) return convo

        val note = ChatMessage.user("[${dropFrom} earlier step(s) removed to save context. Re-check state if needed.]").copy(midTurn = true)
        return head + note + groups.drop(dropFrom).flatten()
    }

    private fun groupExchanges(messages: List<ChatMessage>): List<List<ChatMessage>> {
        val groups = mutableListOf<MutableList<ChatMessage>>()
        for (msg in messages) {
            if (msg.role == Role.Tool && groups.isNotEmpty()) groups.last() += msg else groups += mutableListOf(msg)
        }
        return groups
    }
}
