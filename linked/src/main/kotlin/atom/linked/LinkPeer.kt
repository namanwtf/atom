package atom.linked

import atom.core.llm.ContentPart
import atom.core.llm.ToolSpec
import atom.core.tool.ActionOutcome
import atom.core.tool.Risk
import atom.core.tool.Tool
import atom.core.tool.ToolContext
import atom.core.tool.ToolResult
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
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
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.io.InputStream
import java.io.OutputStream
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

class LinkException(message: String) : Exception(message)

/**
 * One end of a link between two ATOM devices, over an already encrypted stream (see [PinnedTls]). Both ends are
 * equal: each serves its own [tools] and can call the other's (docs/V5.md, decision 5). Messages are JSON-RPC 2.0 in
 * MCP's shape (initialize, tools/list, tools/call, ping), each one a 4-byte big-endian length and that many bytes of
 * UTF-8 JSON.
 *
 * ATOM's own methods: `atom/pair` (the first message of a new phone, proving the QR code's secret), `atom/confirm`
 * (a tool on this device asks the user on the device that called it, the one the user is using) and `atom/setup` (the
 * phone sends its AI setup after the person tapped "Copy my AI setup"; served only where [onSetup] is set, never on a
 * pairing connection, and never offered to an AI as a tool) and `atom/setup/ask` (the computer's "Use the same AI as
 * my phone": the phone asks its user, on the phone, whether to send the setup; nothing is sent without that tap;
 * served only where [onSetupAsk] is set).
 *
 * @param pairing when not null, this end waits for the other's `atom/pair` with this secret before serving anything,
 *   and closes the link on any other first message or a wrong secret.
 * @param onPaired called once that secret was proven, before the answer goes out.
 * @param backPort where this end waits to be dialled ([DialBack]); told to the other end in `atom/pair` and
 *   `initialize`, so a computer can dial a phone it cannot be reached from.
 * @param onBackPort the other end said where it waits to be dialled.
 * @param outgoing this end opened the connection.
 */
class LinkPeer(
    input: InputStream,
    output: OutputStream,
    private val deviceName: String,
    private val tools: () -> List<Tool>,
    private val pairing: ByteArray? = null,
    private val onClose: (reason: String) -> Unit = {},
    private val onPaired: (peerName: String?) -> Unit = {},
    parent: Job? = null,
    private val onSetup: (suspend (LinkSetup) -> String)? = null,
    private val backPort: Int? = null,
    private val onBackPort: (Int) -> Unit = {},
    val outgoing: Boolean = false,
    private val onSetupAsk: (suspend () -> String)? = null,
) {
    private val input = DataInputStream(input.buffered())
    private val output = DataOutputStream(output.buffered())
    private val writeLock = Mutex()
    private val scope = CoroutineScope(SupervisorJob(parent) + Dispatchers.IO)
    private val nextId = AtomicLong(1)
    private val pending = ConcurrentHashMap<Long, CompletableDeferred<JsonObject>>()
    private val callContexts = ConcurrentHashMap<String, ToolContext>()

    @Volatile
    private var paired = pairing == null

    @Volatile
    var closed = false
        private set

    private val ended = CompletableDeferred<String>()

    /** Waits until the link closes and returns why. */
    suspend fun awaitClose(): String = ended.await()

    /** The other device's name, from its initialize request or answer. */
    @Volatile
    var peerName: String? = null
        private set

    fun start(): LinkPeer {
        scope.launch { readLoop() }
        return this
    }

    fun close(reason: String = "closed") {
        if (closed) return
        closed = true
        pending.values.forEach { it.completeExceptionally(LinkException("The link closed: $reason")) }
        pending.clear()
        runCatching { input.close() }
        runCatching { output.close() }
        ended.complete(reason)
        onClose(reason)
        scope.cancel()
    }

    // ---- calling the other device ----------------------------------------------------------------------------

    /** Sends the phone's AI setup; returns what the other device says it did, in plain words. */
    suspend fun sendSetup(setup: LinkSetup): String =
        request("atom/setup", setup.toJson(), SETUP_TIMEOUT_MS).str("note") ?: "Done."

    /**
     * Asks the phone to offer its user, on the phone, to send its AI setup here ("Use the same AI as my phone"). True
     * when the phone is asking; false when its ATOM is older and cannot (then the person taps "Copy my AI setup" on
     * the phone). The setup itself comes later, as `atom/setup`, once the person said yes on the phone.
     */
    suspend fun askSetup(): Boolean = try {
        request("atom/setup/ask", JsonObject(emptyMap()), SETUP_TIMEOUT_MS)
        true
    } catch (e: LinkException) {
        if (e.message?.startsWith(UNKNOWN_METHOD) == true) false else throw e
    }

    /** Proves the QR code's [secret]; the first call of a phone pairing with a computer. */
    suspend fun pair(secret: ByteArray) {
        request("atom/pair", buildJsonObject {
            put("secret", Base64.getUrlEncoder().withoutPadding().encodeToString(secret))
            put("name", deviceName)
            backPort?.let { put(BACK_PORT, it) }
        })
    }

    suspend fun initialize() {
        val r = request("initialize", buildJsonObject {
            put("protocolVersion", PROTOCOL_VERSION)
            put("capabilities", buildJsonObject { put("tools", JsonObject(emptyMap())) })
            put("clientInfo", buildJsonObject { put("name", deviceName); put("version", "1") })
            backPort?.let { put(BACK_PORT, it) }
        })
        peerName = (r["serverInfo"] as? JsonObject)?.str("name") ?: peerName
    }

    suspend fun ping() {
        request("ping", JsonObject(emptyMap()))
    }

    /**
     * The other device's tools as local ones, named `<prefix><name>`. Their risk is the one the other device declares
     * (unknown counts as [Risk.Sensitive]), so this device's runtime asks first just as for its own tools.
     */
    suspend fun remoteTools(prefix: String): List<Tool> {
        val r = request("tools/list", JsonObject(emptyMap()))
        val list = r["tools"] as? JsonArray ?: return emptyList()
        return list.mapNotNull { el ->
            val t = el as? JsonObject ?: return@mapNotNull null
            val name = t.str("name") ?: return@mapNotNull null
            if (!NAME.matches(name)) return@mapNotNull null
            val schema = t["inputSchema"] as? JsonObject ?: buildJsonObject { put("type", "object") }
            val meta = t["_meta"] as? JsonObject
            val risk = meta?.str(META_RISK)?.let { v -> Risk.entries.firstOrNull { it.name == v } } ?: Risk.Sensitive
            RemoteTool(this, name, ToolSpec(prefix + name, "On ${peerName ?: "the linked device"}: ${t.str("description").orEmpty()}", schema), risk)
        }
    }

    internal suspend fun callTool(name: String, args: JsonObject, ctx: ToolContext, timeoutMs: Long): ToolResult {
        val callId = "c" + nextId.getAndIncrement()
        callContexts[callId] = ctx
        try {
            val r = request("tools/call", buildJsonObject {
                put("name", name)
                put("arguments", args)
                put("_meta", buildJsonObject { put(META_CALL, callId) })
            }, timeoutMs)
            return resultFrom(r)
        } finally {
            callContexts.remove(callId)
        }
    }

    private suspend fun request(method: String, params: JsonObject, timeoutMs: Long = DEFAULT_TIMEOUT_MS): JsonObject {
        if (closed) throw LinkException("The link is closed.")
        val id = nextId.getAndIncrement()
        val answer = CompletableDeferred<JsonObject>()
        pending[id] = answer
        try {
            // A link that closed between the check above and now would never answer.
            if (closed) throw LinkException("The link is closed.")
            send(buildJsonObject {
                put("jsonrpc", "2.0")
                put("id", id)
                put("method", method)
                put("params", params)
            })
            val msg = withTimeout(timeoutMs) { answer.await() }
            (msg["error"] as? JsonObject)?.let { throw LinkException(it.str("message") ?: "The linked device refused.") }
            return msg["result"] as? JsonObject ?: JsonObject(emptyMap())
        } finally {
            pending.remove(id)
        }
    }

    // ---- reading -----------------------------------------------------------------------------------------------

    private suspend fun readLoop() {
        try {
            while (!closed) {
                val msg = readFrame() ?: break
                val id = msg["id"]
                val method = msg.str("method")
                when {
                    method == null && id is JsonPrimitive -> id.longOrNull?.let { pending[it]?.complete(msg) }
                    method != null -> {
                        if (!paired && method != "atom/pair") {
                            close("the first message was not the pairing code")
                            return
                        }
                        // Pairing is answered before anything else is read, so nothing can slip in ahead of it.
                        if (method == "atom/pair") handle(id, method, msg["params"] as? JsonObject)
                        else scope.launch { handle(id, method, msg["params"] as? JsonObject) }
                    }
                }
            }
            close("the other device closed the link")
        } catch (e: EOFException) {
            close("the other device closed the link")
        } catch (e: Exception) {
            close(e.message ?: e.javaClass.simpleName)
        }
    }

    private fun readFrame(): JsonObject? {
        val size = try {
            input.readInt()
        } catch (e: EOFException) {
            return null
        }
        if (size <= 0 || size > MAX_FRAME) throw LinkException("bad message size $size")
        val bytes = ByteArray(size)
        input.readFully(bytes)
        return json.parseToJsonElement(bytes.toString(Charsets.UTF_8)).jsonObject
    }

    private suspend fun send(msg: JsonObject) {
        val bytes = msg.toString().toByteArray(Charsets.UTF_8)
        if (bytes.size > MAX_FRAME) throw LinkException("message too large")
        writeLock.withLock {
            withContext(Dispatchers.IO) {
                output.writeInt(bytes.size)
                output.write(bytes)
                output.flush()
            }
        }
    }

    // ---- serving -----------------------------------------------------------------------------------------------

    private suspend fun handle(id: JsonElement?, method: String, params: JsonObject?) {
        val p = params ?: JsonObject(emptyMap())
        val result: Result<JsonObject> = runCatching {
            when (method) {
                "atom/pair" -> pairWith(p)
                "initialize" -> {
                    peerName = (p["clientInfo"] as? JsonObject)?.str("name") ?: peerName
                    tellBackPort(p)
                    buildJsonObject {
                        put("protocolVersion", PROTOCOL_VERSION)
                        put("capabilities", buildJsonObject { put("tools", JsonObject(emptyMap())) })
                        put("serverInfo", buildJsonObject { put("name", deviceName); put("version", "1") })
                    }
                }
                "ping" -> JsonObject(emptyMap())
                "tools/list" -> buildJsonObject {
                    put("tools", buildJsonArray {
                        tools().forEach { t ->
                            add(buildJsonObject {
                                put("name", t.spec.name)
                                put("description", t.spec.description)
                                put("inputSchema", t.spec.parameters)
                                put("annotations", buildJsonObject { put("readOnlyHint", t.risk == Risk.Read) })
                                put("_meta", buildJsonObject { put(META_RISK, t.risk.name) })
                            })
                        }
                    })
                }
                "tools/call" -> serveCall(p)
                "atom/setup" -> {
                    val handler = onSetup ?: throw NoSuchMethod(method)
                    val note = handler(LinkSetup.fromJson(p))
                    buildJsonObject { put("note", note) }
                }
                "atom/setup/ask" -> {
                    val handler = onSetupAsk ?: throw NoSuchMethod(method)
                    buildJsonObject { put("note", handler()) }
                }
                "atom/confirm" -> {
                    val ctx = p.str("callId")?.let(callContexts::get) ?: throw LinkException("no such call")
                    buildJsonObject { put("approved", ctx.confirm(p.str("action") ?: "an action on the linked device")) }
                }
                else -> throw NoSuchMethod(method)
            }
        }
        if (id == null || id is JsonNull) return
        send(buildJsonObject {
            put("jsonrpc", "2.0")
            put("id", id)
            result.fold(
                onSuccess = { put("result", it) },
                onFailure = { e ->
                    put("error", buildJsonObject {
                        put("code", if (e is NoSuchMethod) -32601 else -32000)
                        put("message", e.message ?: "failed")
                    })
                },
            )
        })
        if (method == "atom/pair" && result.isFailure) close("wrong pairing code")
    }

    private fun pairWith(p: JsonObject): JsonObject {
        val expected = pairing ?: throw LinkException("not pairing")
        val got = runCatching { Base64.getUrlDecoder().decode(p.str("secret").orEmpty()) }.getOrDefault(ByteArray(0))
        if (paired || !Fingerprints.same(expected, got)) throw LinkException("wrong pairing code")
        paired = true
        peerName = p.str("name")?.take(PairingCode.MAX_NAME)
        onPaired(peerName)
        tellBackPort(p)
        return buildJsonObject { put("name", deviceName) }
    }

    private fun tellBackPort(p: JsonObject) {
        val port = (p[BACK_PORT] as? JsonPrimitive)?.takeIf { !it.isString }?.intOrNull?.takeIf { it in 1..65535 } ?: return
        runCatching { onBackPort(port) }
    }

    private suspend fun serveCall(p: JsonObject): JsonObject {
        val name = p.str("name") ?: throw LinkException("no tool name")
        val tool = tools().firstOrNull { it.spec.name == name } ?: throw LinkException("This device does not offer $name.")
        val args = p["arguments"] as? JsonObject ?: JsonObject(emptyMap())
        val callId = (p["_meta"] as? JsonObject)?.str(META_CALL)
        val ctx = object : ToolContext {
            override val taskId: String = "link-${peerName ?: "peer"}-${callId ?: "call"}"

            // The user is on the calling device: the question goes there, and no answer means no.
            override suspend fun confirm(action: String): Boolean {
                if (callId == null) return false
                return runCatching {
                    request("atom/confirm", buildJsonObject {
                        put("callId", callId)
                        put("action", action)
                    }, CONFIRM_TIMEOUT_MS)["approved"]?.let { (it as? JsonPrimitive)?.booleanOrNull } == true
                }.getOrDefault(false)
            }
        }
        // The device that acts asks before a risky call, whatever the caller did: the question still goes to the
        // device the user is on, and saying no (or no answer) means the call does not run.
        if (tool.riskFor(args) == Risk.Sensitive) {
            tool.refuseBeforeApproval(args)?.let { return errorResult(it) }
            val what = tool.approvalText(args) ?: tool.approvalRequest(args)?.action ?: "${tool.spec.name} $args"
            if (!ctx.confirm("On $deviceName: $what")) return errorResult("The user said no on ${peerName ?: "the other device"}.")
        }
        val r = withTimeout(tool.timeoutMs ?: DEFAULT_TIMEOUT_MS) { tool.run(args, ctx) }
        return buildJsonObject {
            put("content", buildJsonArray {
                add(buildJsonObject { put("type", "text"); put("text", r.text) })
                r.images.forEach { img ->
                    add(buildJsonObject { put("type", "image"); put("data", img.base64); put("mimeType", img.mimeType) })
                }
            })
            put("isError", r.isError)
            put("_meta", buildJsonObject {
                put(META_SENSITIVE, r.sensitive)
                r.outcome?.let { put(META_OUTCOME, it.name) }
            })
        }
    }

    private fun errorResult(text: String): JsonObject = buildJsonObject {
        put("content", buildJsonArray { add(buildJsonObject { put("type", "text"); put("text", text) }) })
        put("isError", true)
        put("_meta", buildJsonObject { put(META_SENSITIVE, false) })
    }

    private class NoSuchMethod(method: String) : Exception("$UNKNOWN_METHOD $method")

    companion object {
        const val PROTOCOL_VERSION = "2025-06-18"
        const val MAX_FRAME = 8 * 1024 * 1024
        const val DEFAULT_TIMEOUT_MS = 120_000L
        const val SETUP_TIMEOUT_MS = 30_000L
        private const val UNKNOWN_METHOD = "Unknown method"
        const val CONFIRM_TIMEOUT_MS = 120_000L
        private const val META_RISK = "atom/risk"
        private const val META_CALL = "atom/callId"
        private const val META_SENSITIVE = "atom/sensitive"
        private const val META_OUTCOME = "atom/outcome"
        private const val BACK_PORT = "atomBackPort"
        private val NAME = Regex("^[A-Za-z0-9_.-]{1,64}$")
        private val json = Json { ignoreUnknownKeys = true }

        internal fun resultFrom(r: JsonObject): ToolResult {
            val parts = r["content"] as? JsonArray ?: JsonArray(emptyList())
            val text = parts.mapNotNull { (it as? JsonObject)?.takeIf { o -> o.str("type") == "text" }?.str("text") }.joinToString("\n")
            val images = parts.mapNotNull { el ->
                val o = el as? JsonObject ?: return@mapNotNull null
                if (o.str("type") != "image") return@mapNotNull null
                ContentPart.Image(o.str("mimeType") ?: "image/png", o.str("data") ?: return@mapNotNull null)
            }
            val meta = r["_meta"] as? JsonObject
            return ToolResult(
                text = text,
                images = images,
                isError = (r["isError"] as? JsonPrimitive)?.booleanOrNull == true,
                // Unknown counts as sensitive: a phone's notifications or messages must not land in saved history.
                sensitive = (meta?.get(META_SENSITIVE) as? JsonPrimitive)?.booleanOrNull ?: true,
                outcome = meta?.str(META_OUTCOME)?.let { v -> ActionOutcome.entries.firstOrNull { it.name == v } },
            )
        }
    }
}

/** A tool of the linked device, run there. [risk] is what it declares, for listings; see [riskFor]. */
private class RemoteTool(
    private val peer: LinkPeer,
    private val remoteName: String,
    override val spec: ToolSpec,
    override val risk: Risk,
) : Tool {
    override val timeoutMs: Long = LinkPeer.DEFAULT_TIMEOUT_MS

    // The other device asks before its own risky calls (on this device's screen), so this side must not ask again.
    override fun riskFor(args: JsonObject): Risk = if (risk == Risk.Sensitive) Risk.Act else risk

    override suspend fun run(args: JsonObject, ctx: ToolContext): ToolResult = try {
        peer.callTool(remoteName, args, ctx, timeoutMs)
    } catch (e: LinkException) {
        ToolResult.error(e.message ?: "The linked device did not answer.")
    } catch (e: kotlinx.coroutines.TimeoutCancellationException) {
        ToolResult.error("The linked device did not answer in time.")
    }
}

private fun JsonObject.str(key: String): String? = (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull
