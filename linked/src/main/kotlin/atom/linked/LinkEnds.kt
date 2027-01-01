package atom.linked

import atom.core.tool.Tool
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.net.InetAddress
import java.net.InetSocketAddress
import java.security.SecureRandom
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import javax.net.ssl.SSLServerSocket
import javax.net.ssl.SSLSocket

/** A device this one is linked with: its name and the certificate fingerprint saved at pairing. */
data class LinkedDevice(val name: String, val fingerprint: ByteArray) {
    override fun equals(other: Any?): Boolean = other is LinkedDevice && name == other.name && fingerprint.contentEquals(other.fingerprint)
    override fun hashCode(): Int = 31 * name.hashCode() + fingerprint.contentHashCode()
    override fun toString(): String = "LinkedDevice($name, ${Fingerprints.short(fingerprint)})"
}

/**
 * The listening end, on the computer (docs/V5.md): accepts devices it is linked with and, while a pairing code is
 * showing ([openPairing]), one new device that proves that code's secret. Each connection becomes a [LinkPeer]; a
 * pairing connection (`pairing` true in [onPeer]) only proves the code and is closed by the phone right after.
 *
 * @param known the devices already linked; read on every handshake, so a removed device is refused at once.
 * @param onPaired a new device proved the code; save it (the code is then used up).
 */
class LinkListener(
    private val key: LinkKey,
    private val deviceName: String,
    private val known: () -> List<LinkedDevice>,
    private val tools: () -> List<Tool>,
    private val onPeer: (LinkPeer, fingerprint: ByteArray, pairing: Boolean) -> Unit,
    private val onPaired: (LinkedDevice) -> Unit,
    /** A linked phone sent its AI setup; returns what was done, in plain words. Not offered on pairing connections. */
    private val onSetup: (suspend (fingerprint: ByteArray, LinkSetup) -> String)? = null,
    private val random: SecureRandom = SecureRandom(),
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Volatile
    private var secret: ByteArray? = null

    @Volatile
    private var secretUntil = 0L
    private var server: SSLServerSocket? = null

    val port: Int get() = server?.localPort ?: 0

    private fun pairingOpen(): Boolean = secret != null && System.currentTimeMillis() < secretUntil

    /** Starts listening on [bind] (all interfaces by default) and [port] (any free one when 0). */
    fun start(bind: InetAddress? = null, port: Int = 0): LinkListener {
        val ctx = PinnedTls.context(key, PinnedTls.Trust.pairing({ known().map { it.fingerprint } }, ::pairingOpen))
        val s = PinnedTls.configure(ctx.serverSocketFactory.createServerSocket() as SSLServerSocket)
        s.reuseAddress = true
        s.bind(InetSocketAddress(bind, port))
        server = s
        scope.launch {
            while (!s.isClosed) {
                val socket = runCatching { s.accept() as SSLSocket }.getOrNull() ?: continue
                launch { accept(socket) }
            }
        }
        return this
    }

    private suspend fun accept(socket: SSLSocket) {
        val fp = runCatching {
            withContext(Dispatchers.IO) {
                // A device that connects and then says nothing is dropped instead of holding a connection open.
                socket.soTimeout = HANDSHAKE_MS
                socket.startHandshake()
                socket.soTimeout = 0
                PinnedTls.peerFingerprint(socket)
            }
        }.getOrElse {
            runCatching { socket.close() }
            return
        }
        val linked = known().any { Fingerprints.same(it.fingerprint, fp) }
        // An unknown device is let in only to prove the code's secret, and only while the code is showing.
        val code = if (linked) null else secret?.takeIf { pairingOpen() }
        if (!linked && code == null) {
            runCatching { socket.close() }
            return
        }
        val peer = LinkPeer(
            socket.inputStream, socket.outputStream, deviceName, tools,
            pairing = code,
            onClose = { runCatching { socket.close() } },
            onPaired = { name ->
                secret = null
                onPaired(LinkedDevice(name ?: "Phone", fp))
            },
            onSetup = if (linked) onSetup?.let { h -> { setup: LinkSetup -> h(fp, setup) } } else null,
        )
        peer.start()
        onPeer(peer, fp, code != null)
    }

    /**
     * A new pairing code for [host] (this computer's address on the network) and its other addresses [alsoAt], good
     * for [validMs]; any earlier code stops working.
     */
    fun openPairing(host: String, validMs: Long = PAIRING_MS, alsoAt: List<String> = emptyList()): PairingCode {
        val s = PairingCode.newSecret(random)
        secret = s
        secretUntil = System.currentTimeMillis() + validMs
        val also = alsoAt.filter { it != host }.distinct().take(PairingCode.MAX_ALSO)
        return PairingCode(host, port, s, key.fingerprint, deviceName, also)
    }

    fun closePairing() {
        secret = null
    }

    fun stop() {
        runCatching { server?.close() }
        scope.cancel()
    }

    companion object {
        const val PAIRING_MS = 5 * 60_000L
        const val HANDSHAKE_MS = 10_000
    }
}

/** The connecting end, on the phone: pairs from a scanned code, or reconnects to a linked computer. */
object LinkDialer {
    const val CONNECT_TIMEOUT_MS = 10_000
    private const val REFUSED = "The computer at"

    /** How [unreachable]'s text starts, so the phone can replace it with advice about its own network. */
    const val UNREACHABLE = "The phone could not reach the computer"

    /** Connects to the computer in [code], trusting only the key the code names, and proves its secret. */
    suspend fun pair(code: PairingCode, key: LinkKey, deviceName: String, tools: () -> List<Tool>, onClose: (String) -> Unit = {}): LinkPeer =
        pairAt(code, key, deviceName, tools, onClose).peer

    /** A pairing connection and the address of the computer's that answered (kept for reconnecting). */
    class Paired(val peer: LinkPeer, val host: String)

    /**
     * Like [pair], trying every address in the code at once; the first that answers with the computer's key wins and
     * the others are dropped. The key is pinned, so a wrong address cannot pretend to be the computer.
     */
    suspend fun pairAt(code: PairingCode, key: LinkKey, deviceName: String, tools: () -> List<Tool>, onClose: (String) -> Unit = {}): Paired {
        val (peer, host) = openFirst(code.hosts, code.port, PinnedTls.Trust.only(code.fingerprint), key, deviceName, tools, onClose)
        try {
            peer.pair(code.secret)
            peer.initialize()
        } catch (e: Exception) {
            peer.close("pairing failed")
            throw e
        }
        return Paired(peer, host)
    }

    /** Connects to [host]:[port] and accepts only [device]'s key. */
    suspend fun connect(host: String, port: Int, device: LinkedDevice, key: LinkKey, deviceName: String, tools: () -> List<Tool>, onClose: (String) -> Unit = {}): LinkPeer {
        val peer = open(host, port, PinnedTls.Trust.only(device.fingerprint), key, deviceName, tools, onClose)
        try {
            peer.initialize()
        } catch (e: Exception) {
            peer.close("connect failed")
            throw e
        }
        return peer
    }

    /**
     * Opens [hosts] side by side and keeps the first that connects; a late one is closed. Blocking connects cannot be
     * cancelled, so they run outside the caller and never hold it up once one address has answered; they are left to
     * finish (cancelling one mid-connect could leak its socket).
     */
    private suspend fun openFirst(
        hosts: List<String>,
        port: Int,
        trust: PinnedTls.Trust,
        key: LinkKey,
        deviceName: String,
        tools: () -> List<Tool>,
        onClose: (String) -> Unit,
    ): Pair<LinkPeer, String> {
        if (hosts.size == 1) return open(hosts[0], port, trust, key, deviceName, tools, onClose) to hosts[0]
        val first = CompletableDeferred<Pair<LinkPeer, String>>()
        val left = AtomicInteger(hosts.size)
        val refused = AtomicReference<LinkException?>(null)
        val attempts = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        hosts.forEach { host ->
            attempts.launch {
                try {
                    val peer = open(host, port, trust, key, deviceName, tools, onClose)
                    if (!first.complete(peer to host)) peer.close("another address answered")
                } catch (e: Exception) {
                    // Reported once every address has failed; a computer that answered and said no is the better reason.
                    if (e is LinkException && e.message?.startsWith(REFUSED) == true) refused.set(e)
                } finally {
                    if (left.decrementAndGet() == 0) first.completeExceptionally(refused.get() ?: unreachable(hosts, port))
                }
            }
        }
        return try {
            first.await()
        } finally {
            if (!first.isCompleted) first.cancel()
        }
    }

    /** What the person sees when no address answered: what to check, in plain words. */
    fun unreachable(hosts: List<String>, port: Int): LinkException = LinkException(
        "$UNREACHABLE (tried ${hosts.joinToString(", ")} on port $port). " +
            "Put both on the same Wi-Fi, or the same VPN such as Tailscale, and check that the computer's firewall lets ATOM in.",
    )

    private suspend fun open(host: String, port: Int, trust: PinnedTls.Trust, key: LinkKey, deviceName: String, tools: () -> List<Tool>, onClose: (String) -> Unit): LinkPeer =
        withContext(Dispatchers.IO) {
            val ctx = PinnedTls.context(key, trust)
            val socket = PinnedTls.configure(ctx.socketFactory.createSocket() as SSLSocket)
            try {
                socket.connect(InetSocketAddress(host, port), CONNECT_TIMEOUT_MS)
                socket.startHandshake()
            } catch (e: Exception) {
                runCatching { socket.close() }
                throw if (e is javax.net.ssl.SSLException) {
                    LinkException("$REFUSED $host did not accept this phone. The code may have run out: make a new one on the computer and scan it again.")
                } else {
                    unreachable(listOf(host), port)
                }
            }
            LinkPeer(socket.inputStream, socket.outputStream, deviceName, tools, onClose = { reason ->
                runCatching { socket.close() }
                onClose(reason)
            }).start()
        }
}
