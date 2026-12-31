package atom.desktop

import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class LocalAiTest {
    /** A stand-in for Ollama on this machine: [models] listed, pulls answered with [pullLines]. */
    private fun fake(models: List<String>, pullLines: List<String>, use: (LocalAi) -> Unit) {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/api/tags") { ex ->
            val body = """{"models":[${models.joinToString(",") { "{\"name\":\"$it\"}" }}]}""".toByteArray()
            ex.sendResponseHeaders(200, body.size.toLong())
            ex.responseBody.use { it.write(body) }
        }
        server.createContext("/api/pull") { ex ->
            ex.requestBody.readBytes()
            val body = pullLines.joinToString("\n").toByteArray()
            ex.sendResponseHeaders(200, body.size.toLong())
            ex.responseBody.use { it.write(body) }
        }
        server.start()
        try {
            use(LocalAi("http://127.0.0.1:${server.address.port}"))
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun aRunningOllamaListsItsModelsAndDownloadsWithProgress() = fake(
        listOf("qwen3:4b"),
        listOf("""{"status":"pulling"}""", """{"status":"pulling","total":100,"completed":40}""", """{"status":"pulling","total":100,"completed":100}""", """{"status":"success"}"""),
    ) { ai ->
        assertEquals(listOf("qwen3:4b"), ai.models())
        val seen = mutableListOf<Double>()
        assertNull(ai.pull("qwen3:4b") { seen += it })
        assertEquals(listOf(0.4, 1.0), seen)
        val chat = ai.ai("qwen3:4b")
        assertEquals("Offline (Ollama)", chat.label)
        assertTrue(chat.baseUrl.startsWith("http://127.0.0.1:"))
        chat.engine()
    }

    @Test
    fun aFailedDownloadSaysWhy() = fake(emptyList(), listOf("""{"error":"no space left on device"}""")) { ai ->
        assertEquals("Ollama could not download qwen3:4b: no space left on device", ai.pull("qwen3:4b") {})
    }

    @Test
    fun withoutOllamaThereAreNoModels() {
        val free = java.net.ServerSocket(0).use { it.localPort }
        assertNull(LocalAi("http://127.0.0.1:$free").models())
    }
}
