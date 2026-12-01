package atom.llm.cloud

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.intOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody

private val EmptyArray = JsonArray(emptyList())
private val JsonMedia = "application/json".toMediaType()

internal fun JsonObject.obj(key: String): JsonObject? = this[key] as? JsonObject

internal fun JsonObject.arr(key: String): JsonArray = this[key] as? JsonArray ?: EmptyArray

internal fun JsonObject.str(key: String): String? = (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content

internal fun JsonObject.int(key: String): Int? = (this[key] as? JsonPrimitive)?.intOrNull

internal fun JsonObject.bool(key: String): Boolean? = (this[key] as? JsonPrimitive)?.booleanOrNull

internal fun JsonElement.asObject(): JsonObject? = this as? JsonObject

internal fun JsonObject.toRequestBody(): RequestBody = toString().toRequestBody(JsonMedia)

internal fun parseJsonOrNull(text: String): JsonElement? =
    try {
        Json.parseToJsonElement(text)
    } catch (e: IllegalArgumentException) {
        null
    }

/**
 * Tool arguments as an object for wires that need structured input; malformed JSON (a call the output limit cut off)
 * degrades to `{}`, and unquoted values are quoted ([strictly]), so the request body is always valid JSON.
 */
internal fun argumentsObject(argumentsJson: String): JsonObject =
    (parseJsonOrNull(argumentsJson) as? JsonObject)?.let { strictly(it) as JsonObject } ?: JsonObject(emptyMap())

internal fun normalizeArguments(raw: String): String = raw.trim().ifEmpty { "{}" }

/**
 * Tool arguments as they go back to the provider in the history: a call whose arguments are not a JSON object (one
 * the output limit cut off mid-way) goes as `{}`, because providers refuse the whole request over invalid JSON there
 * (DeepSeek answers HTTP 400). The call's result already tells the model what happened to it. Valid arguments go
 * unchanged, byte for byte (the prompt cache stays warm); an object with unquoted values goes as the strict JSON it
 * stands for.
 */
internal fun wireArguments(raw: String): String {
    val normalized = normalizeArguments(raw)
    val parsed = parseJsonOrNull(normalized) as? JsonObject ?: return "{}"
    val strict = strictly(parsed)
    return if (strict == parsed) normalized else strict.toString()
}

private val JsonNumber = Regex("-?(0|[1-9][0-9]*)(\\.[0-9]+)?([eE][+-]?[0-9]+)?")

/**
 * [element] with its unquoted values as the strings they stand for. kotlinx's parser accepts `{"text": hi}` even when
 * not lenient, and writes it back unquoted: the agent then runs the call (its arguments "parse") and every later
 * request replays invalid JSON, which strict providers refuse as they do a cut-off call.
 */
private fun strictly(element: JsonElement): JsonElement = when (element) {
    is JsonObject -> JsonObject(element.mapValues { strictly(it.value) })
    is JsonArray -> JsonArray(element.map(::strictly))
    is JsonPrimitive -> when {
        element.isString || element is JsonNull -> element
        element.content == "true" || element.content == "false" || JsonNumber.matches(element.content) -> element
        else -> JsonPrimitive(element.content)
    }
}
