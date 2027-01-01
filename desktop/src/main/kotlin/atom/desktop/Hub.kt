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
import atom.linked.LinkException
import atom.linked.LinkSetup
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

    /**
     * What to do with a linked phone's AI setup ("Copy my AI setup" on the phone): given the phone's name, returns what
     * was done, in plain words. Unset, the phone is told this computer cannot take it now.
     */
    @Volatile
    var onSetup: (suspend (phone: String, setup: LinkSetup) -> String)? = null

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
        onSetup = { fp, setup ->
            val handler = onSetup ?: throw LinkException("This computer cannot take an AI setup right now. Open ATOM there and try again.")
            val phone = book.devices().firstOrNull { Fingerprints.same(it.fingerprint, fp) }?.name ?: "your phone"
            handler(phone, setup)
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

    /** A new code for a phone to scan, good for [validMs]; [alsoAt] are this computer's other addresses. */
    fun openPairing(host: String, validMs: Long = LinkListener.PAIRING_MS, alsoAt: List<String> = emptyList()): Pair<PairingCode, CompletableDeferred<LinkedDevice>> {
        val wait = CompletableDeferred<LinkedDevice>()
        paired = wait
        return listener.openPairing(host, validMs, alsoAt) to wait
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

        /** This computer's best address for a phone to reach: the first of [localAddresses]. */
        fun localAddress(): String? = localAddresses().firstOrNull()

        /**
         * Every address a phone might reach this computer on, best first: private home or office addresses on real
         * adapters, then VPN addresses such as Tailscale's (100.64.0.0/10), then virtual adapters (Docker, WSL,
         * Hyper-V, VirtualBox, VMware), which a phone can rarely reach. The pairing code carries them all.
         */
        fun localAddresses(): List<String> = runCatching {
            NetworkInterface.getNetworkInterfaces().toList()
                .filter { it.isUp && !it.isLoopback }
                .flatMap { nic -> nic.inetAddresses.toList().filterIsInstance<Inet4Address>().map { nic to it } }
                .mapNotNull { (nic, a) -> rank(nic.name + " " + (nic.displayName ?: ""), a.address)?.let { r -> r to a.hostAddress } }
                .sortedBy { it.first }
                .map { it.second }
                .distinct()
                .take(1 + PairingCode.MAX_ALSO)
        }.getOrDefault(emptyList())

        private val VIRTUAL = Regex("docker|veth|br-|virbr|vmnet|vboxnet|virtualbox|vmware|vethernet|hyper-v|wsl|lxc|lxd|podman", RegexOption.IGNORE_CASE)

        /** A VPN tunnel (Proton VPN, WireGuard, a work VPN): its private address is on the VPN's network, not the home one. */
        private val TUNNEL = Regex("^(utun|ipsec|ppp|tun\\d|tap\\d|wg\\d|proton|nordlynx)", RegexOption.IGNORE_CASE)

        /** Lower is better; null for an address no phone can use (link-local, multicast, public is still allowed last). */
        internal fun rank(adapter: String, ip: ByteArray): Int? {
            if (ip.size != 4) return null
            val a = ip[0].toInt() and 0xff
            val b = ip[1].toInt() and 0xff
            val private = a == 10 || (a == 172 && b in 16..31) || (a == 192 && b == 168)
            val cgnat = a == 100 && b in 64..127
            if (a == 127 || (a == 169 && b == 254) || a >= 224 || a == 0) return null
            val virtual = VIRTUAL.containsMatchIn(adapter) || TUNNEL.containsMatchIn(adapter)
            return when {
                private && !virtual -> if (a == 192) 0 else 1
                cgnat -> 2
                private -> 4
                else -> 3
            }
        }
    }
}

/** Runs one of the phone's tools from the command line; its questions are asked on this terminal. */
suspend fun runTool(tool: Tool, args: JsonObject, answer: (String) -> Boolean): ToolResult =
    tool.run(args, object : ToolContext {
        override val taskId = "desktop"
        override suspend fun confirm(action: String): Boolean = answer(action)
    })
