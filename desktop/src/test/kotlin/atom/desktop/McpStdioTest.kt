package atom.desktop

import atom.core.io.deleteTreeNoFollow
import atom.core.llm.ToolSpec
import atom.core.tool.Risk
import atom.core.tool.Tool
import atom.core.tool.ToolContext
import atom.core.tool.ToolResult
import atom.linked.LinkDialer
import atom.linked.LinkedDevice
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.io.File
import java.io.PipedInputStream
import java.io.PipedOutputStream
import java.io.PrintStream
import java.nio.file.Files
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class McpStdioTest {
    private val dir: File = Files.createTempDirectory("atom-mcp-test").toFile()

    @AfterTest
    fun cleanUp() {
        dir.deleteTreeNoFollow()
    }

    private val ran = AtomicInteger()

    private val phoneTools = listOf(
        object : Tool {
            override val spec = ToolSpec("device_status", "Battery and more", buildJsonObject { put("type", "object") })
            override val risk = Risk.Read
            override suspend fun run(args: JsonObject, ctx: ToolContext) = ToolResult("Battery 80%")
        },
        object : Tool {
            override val spec = ToolSpec("set_alarm", "Sets an alarm", buildJsonObject { put("type", "object") })
            override val risk = Risk.Sensitive
            override suspend fun run(args: JsonObject, ctx: ToolContext): ToolResult {
                ran.incrementAndGet()
                return ToolResult("Alarm set")
            }
        },
    )

    /** An AI app on the computer talking to `atom-desktop mcp`, with a phone linked over the real connection. */
    private inner class Session(elicitation: Boolean, private val answer: Boolean? = null) : AutoCloseable {
        val book = PhoneBook(File(dir, "pc/phones.json"))
        val hub = Hub(DesktopKey.load(File(dir, "pc")), book, "Test computer", 0)
        private val toServer = PipedOutputStream()
        private val serverIn = PipedInputStream(toServer, 1 shl 16)
        private val fromServer = PipedInputStream(1 shl 16)
        private val serverOut = PrintStream(PipedOutputStream(fromServer), true)
        private val lines = LinkedBlockingQueue<JsonObject>()
        private val all = java.util.concurrent.CopyOnWriteArrayList<JsonObject>()
        private val writer = PrintStream(toServer, true)
        private val server = Thread { McpStdio(serverIn.bufferedReader(), serverOut, { w -> hub.phone(timeoutMs = w)?.second }).run() }

        init {
            runBlocking {
                val phoneKey = DesktopKey.load(File(dir, "phone"))
                val (code, paired) = hub.openPairing("127.0.0.1")
                LinkDialer.pair(code, phoneKey, "Test phone", { phoneTools }).close()
                paired.await()
                LinkDialer.connect("127.0.0.1", hub.port, LinkedDevice("Test computer", hub.fingerprint), phoneKey, "Test phone", { phoneTools })
            }
            server.isDaemon = true
            server.start()
            Thread {
                fromServer.bufferedReader().forEachLine { line ->
                    val msg = Json.parseToJsonElement(line).jsonObject
                    if (msg["method"]?.jsonPrimitive?.content == "elicitation/create" && answer != null) {
                        writer.println(buildJsonObject {
                            put("jsonrpc", "2.0")
                            put("id", msg["id"]!!)
                            put("result", buildJsonObject {
                                put("action", "accept")
                                put("content", buildJsonObject { put("allow", answer) })
                            })
                        })
                    }
                    all += msg
                    lines += msg
                }
            }.apply { isDaemon = true }.start()
            send(1, "initialize", buildJsonObject {
                put("protocolVersion", "2025-06-18")
                put("capabilities", if (elicitation) buildJsonObject { put("elicitation", JsonObject(emptyMap())) } else JsonObject(emptyMap()))
            })
        }

        fun send(id: Int, method: String, params: JsonObject = JsonObject(emptyMap())): JsonObject {
            writer.println(buildJsonObject { put("jsonrpc", "2.0"); put("id", id); put("method", method); put("params", params) })
            while (true) {
                val msg = assertNotNull(lines.poll(30, TimeUnit.SECONDS), "no answer to $method")
                if ((msg["id"] as? JsonPrimitive)?.content == "$id") return msg
            }
        }

        fun call(id: Int, tool: String): JsonObject = send(id, "tools/call", buildJsonObject { put("name", tool); put("arguments", JsonObject(emptyMap())) })["result"]!!.jsonObject

        /** Every message the server sent, answers and questions alike. */
        val seen: List<JsonObject> get() = all.toList()

        override fun close() {
            writer.close()
            hub.stop()
        }
    }

    private fun JsonObject.text() = this["content"]!!.jsonArray[0].jsonObject["text"]!!.jsonPrimitive.content
    private fun JsonObject.isError() = this["isError"]!!.jsonPrimitive.content == "true"

    @Test
    fun anAppOnTheComputerListsAndUsesThePhonesTools() = Session(elicitation = true, answer = true).use { s ->
        val names = s.send(2, "tools/list")["result"]!!.jsonObject["tools"]!!.jsonArray.map { it.jsonObject["name"]!!.jsonPrimitive.content }
        assertEquals(listOf("device_status", "set_alarm"), names)
        val status = s.call(3, "device_status")
        assertEquals("Battery 80%", status.text())
        val alarm = s.call(4, "set_alarm")
        assertEquals("Alarm set", alarm.text(), alarm.toString())
        assertEquals(1, ran.get())
        val asked = s.seen.firstOrNull { it["method"]?.jsonPrimitive?.content == "elicitation/create" }
        assertTrue(asked != null && asked["params"]!!.jsonObject["message"]!!.jsonPrimitive.content.startsWith("On Test phone: set_alarm"), asked.toString())
    }

    @Test
    fun aNoFromTheAppMeansTheRiskyToolDoesNotRun() = Session(elicitation = true, answer = false).use { s ->
        val alarm = s.call(2, "set_alarm")
        assertTrue(alarm.isError(), alarm.toString())
        assertEquals(0, ran.get())
    }

    @Test
    fun anAppThatCannotAskIsRefusedRiskyToolsButGetsTheRest() = Session(elicitation = false).use { s ->
        assertEquals("Battery 80%", s.call(2, "device_status").text())
        val alarm = s.call(3, "set_alarm")
        assertTrue(alarm.isError(), alarm.toString())
        assertEquals(0, ran.get())
        assertTrue(s.seen.none { it["method"]?.jsonPrimitive?.content == "elicitation/create" })
    }
}
