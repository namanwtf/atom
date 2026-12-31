package atom.desktop

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration

/**
 * Offline AI on this computer, through Ollama (a free app that runs models on the computer itself): whether it is
 * running, which models it has, and downloading one with progress. Nothing leaves the computer once a model is in.
 * Only this computer's own address is ever called.
 */
class LocalAi(private val base: String = BASE) {
    private val http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build()
    private val json = Json { ignoreUnknownKeys = true }

    /** The models Ollama has, or null when it is not running here. */
    fun models(): List<String>? = runCatching {
        val r = http.send(HttpRequest.newBuilder(URI("$base/api/tags")).timeout(Duration.ofSeconds(3)).GET().build(), HttpResponse.BodyHandlers.ofString())
        if (r.statusCode() != 200) return null
        json.parseToJsonElement(r.body()).jsonObject["models"]?.jsonArray.orEmpty()
            .mapNotNull { it.jsonObject["name"]?.jsonPrimitive?.contentOrNull }
    }.getOrNull()

    /**
     * Downloads [model] (a no-op when it is already there), calling [progress] with a fraction 0..1 when Ollama says
     * how far it is. Returns null when done, or what went wrong in plain words.
     */
    fun pull(model: String, progress: (Double) -> Unit): String? = runCatching {
        val body = buildJsonObject { put("model", model); put("stream", true) }.toString()
        val req = HttpRequest.newBuilder(URI("$base/api/pull")).timeout(Duration.ofHours(3))
            .header("Content-Type", "application/json").POST(HttpRequest.BodyPublishers.ofString(body)).build()
        val r = http.send(req, HttpResponse.BodyHandlers.ofLines())
        if (r.statusCode() != 200) return "Ollama could not download $model (HTTP ${r.statusCode()})."
        var error: String? = null
        var ok = false
        r.body().forEach { line ->
            val o = runCatching { json.parseToJsonElement(line).jsonObject }.getOrNull() ?: return@forEach
            o.str("error")?.let { error = it }
            val total = o["total"]?.jsonPrimitive?.longOrNull
            val done = o["completed"]?.jsonPrimitive?.longOrNull
            if (total != null && done != null && total > 0) progress(done.toDouble() / total)
            if (o.str("status") == "success") ok = true
        }
        when {
            error != null -> "Ollama could not download $model: $error"
            ok -> null
            else -> "The download of $model stopped before it finished. Try again."
        }
    }.getOrElse { "Ollama is not answering on this computer. Open Ollama and try again." }

    /** This computer's AI for chat, answering with [model] through Ollama. */
    fun ai(model: String): DesktopAi = DesktopAi(
        provider = PROVIDER, model = model, key = "ollama", name = "Offline (Ollama)", baseUrl = "$base/v1",
        wire = "OpenAiChat", family = "custom",
    )

    private fun JsonObject.str(k: String) = this[k]?.jsonPrimitive?.contentOrNull

    companion object {
        const val BASE = "http://127.0.0.1:11434"
        const val PROVIDER = "ollama"

        /** A small, capable model that runs on most computers (about 2.5 GB). */
        const val DEFAULT_MODEL = "qwen3:4b"
        const val DOWNLOAD_PAGE = "https://ollama.com/download"
    }
}
