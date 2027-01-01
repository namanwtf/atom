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
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonObject
import java.net.Inet4Address
import java.net.NetworkInterface

/**
 * This computer's end: listens for its phones, pairs new ones and keeps the live connections. When a phone cannot
 * reach this computer (its firewall, a VPN, a wrong address), the computer dials the phone instead ([DialBack]): while
 * a code is showing it looks for the pairing phone every [PAIRING_GAP_MS], and it dials a linked phone that is away
 * every [awayGapMs] where the phone last said it waits.
 *
 * @param tools what this computer offers the linked phones (ComputerTools), asked again on every list and call.
 * @param places where to look for a waiting phone; by default this computer's own network ([NearbyPhones]) and
 *   [alsoTry].
 * @param dialOut whether this computer dials phones at all.
 */
class Hub(
    private val key: LinkKey,
    private val book: PhoneBook,
    val name: String,
    port: Int,
    announce: Boolean = false,
    tools: () -> List<Tool> = { emptyList() },
    places: PhonePlaces? = null,
    alsoTry: List<Pair<String, Int>> = emptyList(),
    dialOut: Boolean = announce || places != null || alsoTry.isNotEmpty(),
    private val awayGapMs: Long = AWAY_GAP_MS,
) {
    private val connected = MutableStateFlow<Map<String, LinkPeer>>(emptyMap())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Volatile
    private var paired: CompletableDeferred<LinkedDevice>? = null

    /** The code showing now and until when it works, for looking for the phone that scans it. */
    @Volatile
    private var showing: PairingCode? = null

    @Volatile
    private var showingUntil = 0L

    /** Bumped when a code is shown, so the search starts at once. */
    private val wake = MutableStateFlow(0L)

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
            showing = null
            paired?.complete(d)
        },
        onSeen = { fp, host, at -> runCatching { book.seen(fp, host, at) } },
        onSetup = { fp, setup ->
            val handler = onSetup ?: throw LinkException("This computer cannot take an AI setup right now. Open ATOM there and try again.")
            val phone = book.devices().firstOrNull { Fingerprints.same(it.fingerprint, fp) }?.name ?: "your phone"
            handler(phone, setup)
        },
    ).start(port = port)

    val port: Int get() = listener.port

    private val announcer: Announcer? = if (announce) localAddress()?.let { Announcer.start(it, listener.port, key.fingerprint) } else null

    private val places: PhonePlaces? = places ?: if (dialOut) NearbyPhones({ announcer }, extra = alsoTry) else null

    init {
        this.places?.let { p -> scope.launch { reachOut(p) } }
    }

    /** Whether the last phone paired because this computer dialled it (the phone could not get in). */
    val pairedByDialling: Boolean get() = listener.pairedByDialling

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
        val code = listener.openPairing(host, validMs, alsoAt)
        showingUntil = System.currentTimeMillis() + validMs
        showing = code
        wake.update { it + 1 }
        return code to wait
    }

    /** The code stops working and this computer stops looking for the phone that would scan it. */
    fun closePairing() {
        listener.closePairing()
        showing = null
    }

    private fun isLive(hex: String): Boolean = connected.value[hex]?.closed == false

    /**
     * Dials the phone that scans the code showing now, and the linked phones that are away, where they wait to be
     * dialled. A phone connected already is left alone, so a link that works is never doubled.
     */
    private suspend fun reachOut(places: PhonePlaces) {
        while (scope.isActive) {
            val seen = wake.value
            val code = showing?.takeIf { System.currentTimeMillis() < showingUntil }
            runCatching {
                val phones = book.all()
                val away = phones.filter { it.host != null && it.backPort != null && !isLive(it.fingerprint) }
                if (code != null || away.isNotEmpty()) {
                    val liveHosts = phones.filter { isLive(it.fingerprint) }.mapNotNull { it.host }.toSet()
                    val targets = away.map { it.host!! to it.backPort!! } +
                        places.find(code?.secret, away.mapNotNull { it.backPort }.toSet())
                    listener.dialAll(targets.distinct().filter { it.first !in liveHosts }) { fp -> isLive(Fingerprints.hex(fp)) }
                }
            }
            val gap = if (showing != null && System.currentTimeMillis() < showingUntil) PAIRING_GAP_MS else awayGapMs
            withTimeoutOrNull(gap) { wake.first { it != seen } }
        }
    }

    /** A connected phone (the one named [name], or any), waiting up to [timeoutMs] for one to dial in. */
    suspend fun phone(name: String? = null, timeoutMs: Long): Pair<String, LinkPeer>? = withTimeoutOrNull(timeoutMs) {
        connected.first { m -> m.values.any { matches(it, name) } }.entries.first { matches(it.value, name) }
    }?.let { (fp, peer) -> (book.all().firstOrNull { it.fingerprint == fp }?.name ?: peer.peerName ?: "phone") to peer }

    private fun matches(p: LinkPeer, name: String?): Boolean = !p.closed && (name == null || p.peerName == name)

    fun stop() {
        scope.cancel()
        announcer?.close()
        listener.stop()
    }

    companion object {
        const val DEFAULT_PORT = 47110

        /** While a code shows: how long between two searches for the phone. */
        const val PAIRING_GAP_MS = 3_000L

        /** How long between two calls to a linked phone that is away. */
        const val AWAY_GAP_MS = 30_000L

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
