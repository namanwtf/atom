package atom.core.llm

import kotlinx.serialization.Serializable

/** A model's public list price in US dollars per million tokens, from the community model catalog. */
@Serializable
data class ModelPrice(
    val inputPerMillion: Double,
    val outputPerMillion: Double,
    /** Price of input read from the provider's prompt cache; null: the same as [inputPerMillion]. */
    val cachedInputPerMillion: Double? = null,
) {
    /**
     * Estimated cost of one request in millionths of a dollar. [inputTokens] includes [cacheReadTokens], as the
     * agent loop counts them. Tokens times dollars per million is exactly micro-dollars.
     */
    fun costMicros(inputTokens: Int, outputTokens: Int, cacheReadTokens: Int = 0): Long {
        val cached = cacheReadTokens.coerceIn(0, inputTokens.coerceAtLeast(0))
        val fresh = (inputTokens - cached).coerceAtLeast(0)
        val micros = fresh * inputPerMillion +
            cached * (cachedInputPerMillion ?: inputPerMillion) +
            outputTokens.coerceAtLeast(0) * outputPerMillion
        return kotlin.math.round(micros).toLong().coerceAtLeast(0)
    }
}
