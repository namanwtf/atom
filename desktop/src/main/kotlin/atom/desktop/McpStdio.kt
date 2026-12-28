package atom.desktop

import atom.core.tool.Tool
import atom.core.tool.ToolContext
import atom.linked.LinkPeer
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import java.io.BufferedReader
import java.io.PrintStream
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/**
 * The phone as an MCP server on stdio, for AI apps on this computer: one JSON-RPC message per line in, one per line
 * out. The tools are the ones the phone offers this computer (Settings > Linked devices). Before a risky call the
 * phone asks; the question is put to the app with MCP elicitation, and an app that cannot ask gets a refusal, never a
 * silent yes.
 */
class McpStdio(
    private val input: BufferedReader,
    private val output: PrintStream,
    /** The phone's link, or null when it is not connected yet; waits up to the given time for one. */
    private val phone: suspend (timeoutMs: Long) -> LinkPeer?,
    private val serverName: String = "atom-phone",
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val pending = ConcurrentHashMap<String, CompletableDeferred<JsonObject>>()
    private val ids = AtomicLong()

    @Volatile
    private var canAsk = false

    @Volatile
    private var tools: List<Tool> = emptyList()

    @Volatile
    private var toolsOf: LinkPeer? = null

    private val loading = Mutex()

    @Volatile
    private var watching = false

    /** Serves until the input closes. */
    fun run() {
        while (true) {
            val line = input.readLine() ?: break
            if (line.isBlank()) continue
            val msg = runCatching { Json.parseToJsonElement(line).jsonObject }.getOrNull()
            if (msg == null) {
                send(error(JsonNull, -32700, "Not JSON"))
                continue
            }
            val id = msg["id"]
            val method = (msg["method"] as? JsonPrimitive)?.contentOrNull
            if (method == null) {
                // A reply to one of our questions.
                (id as? JsonPrimitive)?.contentOrNull?.let { pending.remove(it)?.complete(msg) }
                continue
            }
            if (id == null || id is JsonNull) continue // notifications/initialized and the like
            val params = msg["params"] as? JsonObject ?: JsonObject(emptyMap())
            scope.launch { send(runCatching { handle(id, method, params) }.getOrElse { error(id, -32603, it.message ?: "Failed") }) }
        }
        pending.values.forEach { it.cancel() }
        scope.cancel()
    }

    private suspend fun handle(id: JsonElement, method: String, params: JsonObject): JsonObject = when (method) {
        "initialize" -> {
            canAsk = (params["capabilities"] as? JsonObject)?.containsKey("elicitation") == true
            if (!watching) {
                watching = true
                watch()
            }
            result(id, buildJsonObject {
                put("protocolVersion", (params["protocolVersion"] as? JsonPrimitive)?.contentOrNull ?: PROTOCOL)
                putJsonObject("capabilities") { putJsonObject("tools") { put("listChanged", true) } }
                putJsonObject("serverInfo") { put("name", serverName); put("version", "1") }
                put("instructions", "Tools on the user's phone, through ATOM. Each tool runs on the phone; the user chooses on the phone which kinds of tools this computer may use.")
            })
        }
        "ping" -> result(id, JsonObject(emptyMap()))
        "tools/list" -> result(id, buildJsonObject {
            put("tools", buildJsonArray {
                current(LIST_WAIT_MS).forEach { t ->
                    add(buildJsonObject {
                        put("name", t.spec.name)
                        put("description", t.spec.description)
                        put("inputSchema", t.spec.parameters)
                    })
                }
            })
        })
        "tools/call" -> {
            val name = (params["name"] as? JsonPrimitive)?.contentOrNull.orEmpty()
            val args = params["arguments"] as? JsonObject ?: JsonObject(emptyMap())
            val tool = current(CALL_WAIT_MS).firstOrNull { it.spec.name == name }
            if (tool == null) {
                callResult(id, if (toolsOf == null) "The phone is not connected. Turn on Linked devices in ATOM on the phone." else "The phone does not offer $name.", true)
            } else {
                val r = tool.run(args, object : ToolContext {
                    override val taskId = "mcp"
                    override suspend fun confirm(action: String): Boolean = ask(action)
                })
                result(id, buildJsonObject {
                    put("content", buildJsonArray {
                        add(buildJsonObject { put("type", "text"); put("text", r.text) })
                        r.images.forEach { img -> add(buildJsonObject { put("type", "image"); put("data", img.base64); put("mimeType", img.mimeType) }) }
                    })
                    put("isError", r.isError)
                })
            }
        }
        else -> error(id, -32601, "No method $method")
    }

    /** The phone's tools; waits up to [waitMs] for the phone when it is not connected. */
    private suspend fun current(waitMs: Long): List<Tool> {
        toolsOf?.takeIf { !it.closed }?.let { return tools }
        val peer = phone(waitMs) ?: return emptyList()
        load(peer)
        return tools
    }

    private suspend fun load(peer: LinkPeer): Boolean = loading.withLock {
        if (peer === toolsOf) return false
        tools = runCatching { peer.remoteTools("") }.getOrDefault(emptyList())
        toolsOf = peer
        true
    }

    /** Tells the app each time the phone connects or drops, so it asks for the list again. */
    private fun watch() = scope.launch {
        while (true) {
            val peer = phone(WATCH_MS) ?: continue
            if (load(peer)) notifyChanged()
            peer.awaitClose()
            notifyChanged()
        }
    }

    private fun notifyChanged() = send(buildJsonObject { put("jsonrpc", "2.0"); put("method", "notifications/tools/list_changed") })

    /** Puts the phone's question to the app; anything but a clear yes is a no. */
    private suspend fun ask(action: String): Boolean {
        if (!canAsk) return false
        val qid = "atom-q-${ids.incrementAndGet()}"
        val reply = CompletableDeferred<JsonObject>()
        pending[qid] = reply
        send(buildJsonObject {
            put("jsonrpc", "2.0")
            put("id", qid)
            put("method", "elicitation/create")
            putJsonObject("params") {
                put("message", action)
                putJsonObject("requestedSchema") {
                    put("type", "object")
                    putJsonObject("properties") {
                        putJsonObject("allow") { put("type", "boolean"); put("title", "Allow"); put("default", false) }
                    }
                    put("required", buildJsonArray { add(JsonPrimitive("allow")) })
                }
            }
        })
        val answer = withTimeoutOrNull(ASK_MS) { reply.await() }
        pending.remove(qid)
        val result = answer?.get("result") as? JsonObject ?: return false
        if ((result["action"] as? JsonPrimitive)?.contentOrNull != "accept") return false
        return ((result["content"] as? JsonObject)?.get("allow") as? JsonPrimitive)?.booleanOrNull == true
    }

    @Synchronized
    private fun send(msg: JsonObject) {
        output.println(msg.toString())
        output.flush()
    }

    private fun result(id: JsonElement, value: JsonObject) = buildJsonObject {
        put("jsonrpc", "2.0")
        put("id", id)
        put("result", value)
    }

    private fun callResult(id: JsonElement, text: String, isError: Boolean) = result(id, buildJsonObject {
        put("content", JsonArray(listOf(buildJsonObject { put("type", "text"); put("text", text) })))
        put("isError", isError)
    })

    private fun error(id: JsonElement, code: Int, message: String) = buildJsonObject {
        put("jsonrpc", "2.0")
        put("id", id)
        putJsonObject("error") { put("code", code); put("message", message) }
    }

    companion object {
        const val PROTOCOL = "2025-06-18"
        const val LIST_WAIT_MS = 20_000L
        const val CALL_WAIT_MS = 30_000L
        const val ASK_MS = 5 * 60_000L
        const val WATCH_MS = 60 * 60_000L
    }
}

