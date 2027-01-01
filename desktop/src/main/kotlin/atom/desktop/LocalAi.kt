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

    /** A model Ollama has on this computer, with its size on disk. */
    data class Installed(val name: String, val bytes: Long)

    /** The models Ollama has, with their sizes, or null when it is not running here. */
    fun installed(): List<Installed>? = runCatching {
        val r = http.send(HttpRequest.newBuilder(URI("$base/api/tags")).timeout(Duration.ofSeconds(3)).GET().build(), HttpResponse.BodyHandlers.ofString())
        if (r.statusCode() != 200) return null
        json.parseToJsonElement(r.body()).jsonObject["models"]?.jsonArray.orEmpty().mapNotNull {
            val o = it.jsonObject
            val name = o.str("name") ?: return@mapNotNull null
            Installed(name, o["size"]?.jsonPrimitive?.longOrNull ?: 0L)
        }
    }.getOrNull()

    /**
     * Downloads [model] (a no-op when it is already there), calling [progress] with a fraction 0..1 when Ollama says
     * how far it is. Returns null when done, or what went wrong in plain words.
     */
    fun pull(model: String, progress: (Double) -> Unit): String? = download(model, { false }) { done, total -> progress(done.toDouble() / total) }

    /**
     * Downloads [model] as [pull] does, with bytes: [progress] gets how much of the model's main part is in and its
     * size. Stops soon after [stop] turns true, and then returns [STOPPED].
     */
    fun download(model: String, stop: () -> Boolean, progress: (done: Long, total: Long) -> Unit): String? {
        var stopped = false
        return runCatching {
            val body = buildJsonObject { put("model", model); put("stream", true) }.toString()
            val req = HttpRequest.newBuilder(URI("$base/api/pull")).timeout(Duration.ofHours(3))
                .header("Content-Type", "application/json").POST(HttpRequest.BodyPublishers.ofString(body)).build()
            val r = http.send(req, HttpResponse.BodyHandlers.ofInputStream())
            if (r.statusCode() != 200) {
                r.body().close()
                return "Ollama could not download $model (HTTP ${r.statusCode()})."
            }
            var error: String? = null
            var ok = false
            // The model comes in parts; the biggest is the model itself, the others are a few bytes each.
            var biggest = 0L
            r.body().bufferedReader().use { lines ->
                while (true) {
                    if (stop()) {
                        stopped = true
                        break
                    }
                    val line = lines.readLine() ?: break
                    val o = runCatching { json.parseToJsonElement(line).jsonObject }.getOrNull() ?: continue
                    o.str("error")?.let { error = it }
                    val total = o["total"]?.jsonPrimitive?.longOrNull
                    val done = o["completed"]?.jsonPrimitive?.longOrNull
                    if (total != null && done != null && total > 0 && total >= biggest) {
                        biggest = total
                        progress(done.coerceAtMost(total), total)
                    }
                    if (o.str("status") == "success") ok = true
                }
            }
            when {
                stopped -> STOPPED
                error != null -> "Ollama could not download $model: $error"
                ok -> null
                else -> "The download of $model stopped before it finished. Try again."
            }
        }.getOrElse { if (stopped || stop()) STOPPED else "Ollama is not answering on this computer. Open Ollama and try again." }
    }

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

        /** What [download] returns when it was stopped. */
        const val STOPPED = "Download stopped."

        /** An offline model to offer: its name in Ollama, a short name for people, its download size and what it suits. */
        data class Choice(val model: String, val title: String, val gb: Double, val note: String, val memoryGb: Int)

        /** The models offered, smallest first; all can use ATOM's tools. Sizes are Ollama's downloads. */
        val CHOICES = listOf(
            Choice("qwen3:1.7b", "Small", 1.4, "Quick on any computer. Fine for simple questions.", 4),
            Choice("qwen3:4b", "Medium", 2.5, "Good answers on most computers.", 8),
            Choice("qwen3:8b", "Large", 5.2, "The best answers. Needs 16 GB of memory.", 16),
        )

        /** The biggest of [CHOICES] that suits a computer with [memoryGb] of memory (Medium when unknown). */
        fun recommended(memoryGb: Long?): Choice {
            val have = memoryGb ?: return CHOICES[1]
            return CHOICES.lastOrNull { it.memoryGb <= have } ?: CHOICES.first()
        }

        /** This computer's memory in whole GB, or null when Java cannot tell. */
        fun memoryGb(): Long? = runCatching {
            val os = java.lang.management.ManagementFactory.getOperatingSystemMXBean() as com.sun.management.OperatingSystemMXBean
            (os.totalMemorySize + (512L shl 20)) / (1L shl 30)
        }.getOrNull()?.takeIf { it > 0 }

        /** A size for people, in the units Ollama shows: "2.5 GB", "640 MB". */
        fun size(bytes: Long): String = when {
            bytes >= 1_000_000_000L -> "%.1f GB".format(java.util.Locale.ROOT, bytes / 1e9)
            else -> "${(bytes / 1_000_000L).coerceAtLeast(1)} MB"
        }
    }
}
