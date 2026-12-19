package atom.voice.live

import atom.core.llm.ToolSpec
import java.util.Base64
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

/**
 * OpenAI's Realtime API over a WebSocket: 24 kHz PCM both ways, the model's own turn detection, screen pictures as
 * conversation items, function calls answered with a function_call_output and a new response. Both the current
 * event names and the older beta ones are understood.
 */
object OpenAiRealtime : LiveProtocol {
    const val MODEL = "gpt-realtime"
    override val provider = "openai"
    override val inputRate = 24_000
    override val outputRate = 24_000

    // Every picture stays in the conversation, so a changed screen is sent at most every few seconds.
    override val frameEveryMs = 3_000L

    override fun socketUrl(model: String) = "https://api.openai.com/v1/realtime?model=" + java.net.URLEncoder.encode(model, "UTF-8")

    override fun headers(key: String) = mapOf("Authorization" to "Bearer $key")

    override fun setup(model: String, instructions: String, tools: List<ToolSpec>): List<JsonObject> = listOf(
        buildJsonObject {
            put("type", "session.update")
            putJsonObject("session") {
                put("type", "realtime")
                put("model", model)
                put("instructions", instructions)
                putJsonArray("output_modalities") { add(JsonPrimitive("audio")) }
                putJsonObject("audio") {
                    putJsonObject("input") {
                        putJsonObject("format") { put("type", "audio/pcm"); put("rate", inputRate) }
                        putJsonObject("turn_detection") { put("type", "semantic_vad") }
                        putJsonObject("transcription") { put("model", "gpt-4o-mini-transcribe") }
                    }
                    putJsonObject("output") {
                        putJsonObject("format") { put("type", "audio/pcm"); put("rate", outputRate) }
                    }
                }
                if (tools.isNotEmpty()) {
                    putJsonArray("tools") {
                        tools.forEach { t ->
                            add(buildJsonObject {
                                put("type", "function")
                                put("name", t.name)
                                put("description", t.description)
                                put("parameters", t.parameters)
                            })
                        }
                    }
                    put("tool_choice", "auto")
                }
            }
        },
    )

    override fun audio(pcm16: ByteArray): JsonObject = buildJsonObject {
        put("type", "input_audio_buffer.append")
        put("audio", Base64.getEncoder().encodeToString(pcm16))
    }

    override fun frame(jpeg: ByteArray): JsonObject = item("user") {
        add(buildJsonObject {
            put("type", "input_image")
            put("image_url", "data:image/jpeg;base64," + Base64.getEncoder().encodeToString(jpeg))
        })
    }

    override fun note(text: String): JsonObject = item("system") {
        add(buildJsonObject { put("type", "input_text"); put("text", text) })
    }

    override fun toolResponse(id: String, name: String, result: String, isError: Boolean): List<JsonObject> = listOf(
        buildJsonObject {
            put("type", "conversation.item.create")
            putJsonObject("item") {
                put("type", "function_call_output")
                put("call_id", id)
                put("output", if (isError) "Error: $result" else result)
            }
        },
        buildJsonObject { put("type", "response.create") },
    )

    private fun item(role: String, content: kotlinx.serialization.json.JsonArrayBuilder.() -> Unit): JsonObject = buildJsonObject {
        put("type", "conversation.item.create")
        putJsonObject("item") {
            put("type", "message")
            put("role", role)
            putJsonArray("content", content)
        }
    }

    override fun parse(message: JsonObject): List<LiveEvent> {
        fun str(o: JsonObject?, k: String) = (o?.get(k) as? JsonPrimitive)?.contentOrNull
        return when (str(message, "type")) {
            "session.updated" -> listOf(LiveEvent.Ready)
            "response.output_audio.delta", "response.audio.delta" ->
                str(message, "delta")?.let { d -> runCatching { Base64.getDecoder().decode(d) }.getOrNull() }?.let { listOf(LiveEvent.Speech(it)) }.orEmpty()
            "response.output_audio_transcript.delta", "response.audio_transcript.delta" ->
                str(message, "delta")?.takeIf { it.isNotEmpty() }?.let { listOf(LiveEvent.Said(it)) }.orEmpty()
            "conversation.item.input_audio_transcription.completed" ->
                str(message, "transcript")?.takeIf { it.isNotBlank() }?.let { listOf(LiveEvent.Heard(it)) }.orEmpty()
            // The user started talking: the server stops its answer; the speaker must stop too.
            "input_audio_buffer.speech_started" -> listOf(LiveEvent.Interrupted)
            "response.done" -> listOf(LiveEvent.TurnDone)
            "response.function_call_arguments.done" -> {
                val name = str(message, "name") ?: return emptyList()
                val args = runCatching { Json.parseToJsonElement(str(message, "arguments").orEmpty().ifBlank { "{}" }) as? JsonObject }.getOrNull()
                listOf(LiveEvent.Call(str(message, "call_id").orEmpty(), name, args ?: JsonObject(emptyMap())))
            }
            "error" -> {
                val e = message["error"] as? JsonObject
                val code = str(e, "code").orEmpty()
                listOf(LiveEvent.Problem(str(e, "message") ?: code.ifEmpty { "error" }, fatal = code in FATAL))
            }
            else -> emptyList()
        }
    }

    /** Errors after which the session cannot go on; others (a cancel with nothing to cancel) are ignored. */
    private val FATAL = setOf("invalid_api_key", "insufficient_quota", "model_not_found", "session_expired", "rate_limit_exceeded")
}
