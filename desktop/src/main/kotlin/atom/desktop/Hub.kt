package atom.desktop

import atom.core.tool.Tool
import atom.core.tool.ToolContext
import atom.core.tool.ToolResult
import atom.linked.Fingerprints
import atom.linked.LinkKey
import atom.linked.LinkListener
import atom.linked.LinkPeer
import atom.linked.LinkedDevice
import atom.linked.PairingCode
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonObject
import java.net.Inet4Address
import java.net.NetworkInterface

/** This computer's end: listens for its phones, pairs new ones and keeps the live connections. */
/**
 * @param tools what this computer offers the linked phones (ComputerTools), asked again on every list and call.
 */
class Hub(
    private val key: LinkKey,
    private val book: PhoneBook,
    val name: String,
    port: Int,
    announce: Boolean = false,
    tools: () -> List<Tool> = { emptyList() },
) {
    private val connected = MutableStateFlow<Map<String, LinkPeer>>(emptyMap())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Volatile
    private var paired: CompletableDeferred<LinkedDevice>? = null

    private val listener = LinkListener(
        key = key,
        deviceName = name,
        known = { book.devices() },
        tools = tools,
        onPeer = { peer, fp, pairing -> if (!pairing) track(peer, fp) },
        onPaired = { d ->
            book.add(d)
            paired?.complete(d)
        },
    ).start(port = port)

    val port: Int get() = listener.port

    private val announcer: Announcer? = if (announce) localAddress()?.let { Announcer.start(it, listener.port, key.fingerprint) } else null

    val fingerprint: ByteArray get() = key.fingerprint

    /** The phones connected right now, by key fingerprint (hex). */
    val live: StateFlow<Map<String, LinkPeer>> get() = connected

    /** A linked phone's connection, kept until it closes. A pairing connection only proves the code and is not kept. */
    private fun track(peer: LinkPeer, fp: ByteArray) {
        val hex = Fingerprints.hex(fp)
        connected.update { it + (hex to peer) }
        scope.launch {
            peer.awaitClose()
            connected.update { m -> if (m[hex] === peer) m - hex else m }
        }
    }

    /** A new code for a phone to scan, good for [validMs]. */
    fun openPairing(host: String, validMs: Long = LinkListener.PAIRING_MS): Pair<PairingCode, CompletableDeferred<LinkedDevice>> {
        val wait = CompletableDeferred<LinkedDevice>()
        paired = wait
        return listener.openPairing(host, validMs) to wait
    }

    /** A connected phone (the one named [name], or any), waiting up to [timeoutMs] for one to dial in. */
    suspend fun phone(name: String? = null, timeoutMs: Long): Pair<String, LinkPeer>? = withTimeoutOrNull(timeoutMs) {
        connected.first { m -> m.values.any { matches(it, name) } }.entries.first { matches(it.value, name) }
    }?.let { (fp, peer) -> (book.all().firstOrNull { it.fingerprint == fp }?.name ?: peer.peerName ?: "phone") to peer }

    private fun matches(p: LinkPeer, name: String?): Boolean = !p.closed && (name == null || p.peerName == name)

    fun stop() {
        announcer?.close()
        listener.stop()
        scope.cancel()
    }

    companion object {
        const val DEFAULT_PORT = 47110

        /** This computer's address on the local network, for the code: the first private IPv4 address of a live interface. */
        fun localAddress(): String? = runCatching {
            NetworkInterface.getNetworkInterfaces().toList()
                .filter { it.isUp && !it.isLoopback && !it.isVirtual }
                .flatMap { it.inetAddresses.toList() }
                .filterIsInstance<Inet4Address>()
                .firstOrNull { it.isSiteLocalAddress }?.hostAddress
        }.getOrNull()
    }
}

/** Runs one of the phone's tools from the command line; its questions are asked on this terminal. */
suspend fun runTool(tool: Tool, args: JsonObject, answer: (String) -> Boolean): ToolResult =
    tool.run(args, object : ToolContext {
        override val taskId = "desktop"
        override suspend fun confirm(action: String): Boolean = answer(action)
    })
