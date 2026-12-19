package atom.voice.live

import atom.core.llm.ToolSpec
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import java.util.Base64

/**
 * The messages of Google's Live API (BidiGenerateContent over a WebSocket): a setup, then the microphone as 16 kHz
 * PCM and the screen as JPEG frames; the model answers with 24 kHz PCM speech and asks for tool calls. Pure JSON in
 * and out, so it is tested without a phone or a key.
 */
object GeminiLive : LiveProtocol {
    const val HOST = "generativelanguage.googleapis.com"
    const val INPUT_RATE = 16_000
    const val OUTPUT_RATE = 24_000
    override val provider = "gemini"
    override val inputRate = INPUT_RATE
    override val outputRate = OUTPUT_RATE
    override val frameEveryMs = 1_000L

    /** The key goes in the [KEY_HEADER] header, not the address, so it never shows up in a logged URL. */
    const val SOCKET_URL = "https://$HOST/ws/google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent"
    const val MODELS_URL = "https://$HOST/v1beta/models?pageSize=1000"
    const val KEY_HEADER = "x-goog-api-key"

    override fun socketUrl(model: String) = SOCKET_URL

    override fun headers(key: String) = mapOf(KEY_HEADER to key)

    /**
     * The best model for a live voice session from a models list: one that supports bidiGenerateContent, a
     * native-audio model first (it hears tone and speaks naturally), then the newest by name. Null when none can.
     */
    fun pickModel(models: JsonObject): String? {
        val live = (models["models"] as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }.filter { m ->
            (m["supportedGenerationMethods"] as? JsonArray).orEmpty().any { (it as? JsonPrimitive)?.contentOrNull == "bidiGenerateContent" }
        }.mapNotNull { (it["name"] as? JsonPrimitive)?.contentOrNull }
        if (live.isEmpty()) return null
        return live.sortedWith(
            compareByDescending<String> { "native-audio" in it }
                .thenByDescending { "flash" in it && "lite" !in it }
                .thenBy { "preview" in it || "exp" in it }
                .thenByDescending { versionOf(it) }
                .thenByDescending { it },
        ).first()
    }

    /** "models/gemini-3.8-flash-live" -> 3.8, so 10.0 sorts above 9.5. */
    private fun versionOf(name: String): Double =
        Regex("""(\d+(?:\.\d+)?)""").find(name.substringAfter("gemini-", ""))?.value?.toDoubleOrNull() ?: 0.0

    override fun setup(model: String, instructions: String, tools: List<ToolSpec>): List<JsonObject> = listOf(setupMessage(model, instructions, tools))

    fun setupMessage(model: String, instructions: String, tools: List<ToolSpec>): JsonObject = buildJsonObject {
        putJsonObject("setup") {
            put("model", if (model.startsWith("models/")) model else "models/$model")
            putJsonObject("generationConfig") {
                putJsonArray("responseModalities") { add(JsonPrimitive("AUDIO")) }
            }
            putJsonObject("systemInstruction") {
                putJsonArray("parts") { add(buildJsonObject { put("text", instructions) }) }
            }
            if (tools.isNotEmpty()) {
                putJsonArray("tools") {
                    add(buildJsonObject {
                        putJsonArray("functionDeclarations") {
                            tools.forEach { t ->
                                add(buildJsonObject {
                                    put("name", t.name)
                                    put("description", t.description)
                                    // Gemini refuses an OBJECT with no properties: a tool without parameters sends none.
                                    val params = schema(t.parameters)
                                    if (((params as? JsonObject)?.get("properties") as? JsonObject)?.isNotEmpty() == true) put("parameters", params)
                                })
                            }
                        }
                    })
                }
            }
            // What the user said and what the model said, as text: shown on screen and used as the user's own words.
            putJsonObject("inputAudioTranscription") {}
            putJsonObject("outputAudioTranscription") {}
            // Audio with video is cut after a few minutes unless older context is compressed.
            putJsonObject("contextWindowCompression") { putJsonObject("slidingWindow") {} }
        }
    }

    override fun audio(pcm16: ByteArray): JsonObject = realtime("audio", "audio/pcm;rate=$INPUT_RATE", pcm16)

    override fun frame(jpeg: ByteArray): JsonObject = realtime("video", "image/jpeg", jpeg)

    /** A note from ATOM, not the user (the screen became private, the session is about to end). */
    override fun note(text: String): JsonObject = buildJsonObject {
        putJsonObject("realtimeInput") { put("text", text) }
    }

    override fun toolResponse(id: String, name: String, result: String, isError: Boolean): List<JsonObject> = listOf(toolResponseMessage(id, name, result, isError))

    fun toolResponseMessage(id: String, name: String, result: String, isError: Boolean): JsonObject = buildJsonObject {
        putJsonObject("toolResponse") {
            putJsonArray("functionResponses") {
                add(buildJsonObject {
                    put("id", id)
                    put("name", name)
                    putJsonObject("response") { put(if (isError) "error" else "result", result) }
                })
            }
        }
    }

    private fun realtime(kind: String, mime: String, bytes: ByteArray): JsonObject = buildJsonObject {
        putJsonObject("realtimeInput") {
            putJsonObject(kind) {
                put("mimeType", mime)
                put("data", Base64.getEncoder().encodeToString(bytes))
            }
        }
    }

    override fun parse(message: JsonObject): List<LiveEvent> {
        val out = ArrayList<LiveEvent>()
        if (message.containsKey("setupComplete")) out += LiveEvent.Ready
        (message["serverContent"] as? JsonObject)?.let { c ->
            (c["inputTranscription"] as? JsonObject)?.text()?.let { out += LiveEvent.Heard(it) }
            (c["outputTranscription"] as? JsonObject)?.text()?.let { out += LiveEvent.Said(it) }
            ((c["modelTurn"] as? JsonObject)?.get("parts") as? JsonArray).orEmpty().forEach { p ->
                val inline = (p as? JsonObject)?.get("inlineData") as? JsonObject ?: return@forEach
                val mime = (inline["mimeType"] as? JsonPrimitive)?.contentOrNull.orEmpty()
                val data = (inline["data"] as? JsonPrimitive)?.contentOrNull ?: return@forEach
                if (mime.startsWith("audio/")) runCatching { Base64.getDecoder().decode(data) }.getOrNull()?.let { out += LiveEvent.Speech(it) }
            }
            if ((c["interrupted"] as? JsonPrimitive)?.contentOrNull == "true") out += LiveEvent.Interrupted
            if ((c["turnComplete"] as? JsonPrimitive)?.contentOrNull == "true") out += LiveEvent.TurnDone
        }
        ((message["toolCall"] as? JsonObject)?.get("functionCalls") as? JsonArray).orEmpty().forEach { f ->
            val o = f as? JsonObject ?: return@forEach
            val name = (o["name"] as? JsonPrimitive)?.contentOrNull ?: return@forEach
            out += LiveEvent.Call((o["id"] as? JsonPrimitive)?.contentOrNull.orEmpty(), name, o["args"] as? JsonObject ?: JsonObject(emptyMap()))
        }
        (message["toolCallCancellation"] as? JsonObject)?.let { c ->
            out += LiveEvent.Cancelled((c["ids"] as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.contentOrNull })
        }
        if (message.containsKey("goAway")) out += LiveEvent.GoingAway
        return out
    }

    private fun JsonObject.text(): String? = (this["text"] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }

    private val GEMINI_FORMATS = setOf("enum", "date-time", "int32", "int64", "float", "double")

    /**
     * A tool's JSON schema in the subset the Live API takes: types in capitals, and only the keys it knows
     * (additionalProperties, defaults and the like are dropped, since they fail the setup).
     */
    fun schema(element: JsonElement): JsonElement {
        val o = element as? JsonObject ?: return element
        return buildJsonObject {
            for ((k, v) in o) {
                when (k) {
                    // ["string", "null"] in JSON Schema: the first real type, and nullable.
                    "type" -> {
                        val types = (v as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull } ?: listOfNotNull((v as? JsonPrimitive)?.contentOrNull)
                        put("type", (types.firstOrNull { it != "null" } ?: "string").uppercase())
                        if ("null" in types) put("nullable", true)
                    }
                    "description", "nullable" -> put(k, v)
                    // Gemini accepts only these formats; any other is dropped rather than failing the whole setup.
                    "format" -> if ((v as? JsonPrimitive)?.contentOrNull in GEMINI_FORMATS) put(k, v)
                    "enum" -> (v as? JsonArray)?.let { e -> put("enum", buildJsonArray { e.forEach { (it as? JsonPrimitive)?.let { p -> add(JsonPrimitive(p.content)) } } }) }
                    "required" -> put("required", v)
                    "items" -> put("items", schema(v))
                    "properties" -> (v as? JsonObject)?.let { props -> put("properties", buildJsonObject { props.forEach { (pk, pv) -> put(pk, schema(pv)) } }) }
                }
            }
        }
    }
}
