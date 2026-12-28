package atom.linked

import atom.core.tool.Tool
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.net.InetAddress
import java.net.InetSocketAddress
import java.security.KeyStore
import java.security.SecureRandom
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
 * showing ([openPairing]), one new device that proves that code's secret. Each connection becomes a [LinkPeer].
 *
 * @param known the devices already linked; read on every handshake, so a removed device is refused at once.
 * @param onPaired a new device proved the code; save it (the code is then used up).
 */
class LinkListener(
    private val keyStore: KeyStore,
    private val password: CharArray?,
    private val deviceName: String,
    private val known: () -> List<LinkedDevice>,
    private val tools: () -> List<Tool>,
    private val onPeer: (LinkPeer, fingerprint: ByteArray) -> Unit,
    private val onPaired: (LinkedDevice) -> Unit,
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
        val ctx = PinnedTls.context(keyStore, password, PinnedTls.Trust.pairing({ known().map { it.fingerprint } }, ::pairingOpen))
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
        )
        peer.start()
        onPeer(peer, fp)
    }

    /**
     * A new pairing code for [host] (this computer's address on the network), good for [validMs]; any earlier code
     * stops working. [fingerprint] is this computer's certificate fingerprint.
     */
    fun openPairing(host: String, fingerprint: ByteArray, validMs: Long = PAIRING_MS): PairingCode {
        val s = PairingCode.newSecret(random)
        secret = s
        secretUntil = System.currentTimeMillis() + validMs
        return PairingCode(host, port, s, fingerprint, deviceName)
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

    /** Connects to the computer in [code], trusting only the key the code names, and proves its secret. */
    suspend fun pair(code: PairingCode, keyStore: KeyStore, password: CharArray?, deviceName: String, tools: () -> List<Tool>, onClose: (String) -> Unit = {}): LinkPeer {
        val peer = open(code.host, code.port, PinnedTls.Trust.only(code.fingerprint), keyStore, password, deviceName, tools, onClose)
        try {
            peer.pair(code.secret)
            peer.initialize()
        } catch (e: Exception) {
            peer.close("pairing failed")
            throw e
        }
        return peer
    }

    /** Connects to [host]:[port] and accepts only [device]'s key. */
    suspend fun connect(host: String, port: Int, device: LinkedDevice, keyStore: KeyStore, password: CharArray?, deviceName: String, tools: () -> List<Tool>, onClose: (String) -> Unit = {}): LinkPeer {
        val peer = open(host, port, PinnedTls.Trust.only(device.fingerprint), keyStore, password, deviceName, tools, onClose)
        try {
            peer.initialize()
        } catch (e: Exception) {
            peer.close("connect failed")
            throw e
        }
        return peer
    }

    private suspend fun open(host: String, port: Int, trust: PinnedTls.Trust, keyStore: KeyStore, password: CharArray?, deviceName: String, tools: () -> List<Tool>, onClose: (String) -> Unit): LinkPeer =
        withContext(Dispatchers.IO) {
            val ctx = PinnedTls.context(keyStore, password, trust)
            val socket = PinnedTls.configure(ctx.socketFactory.createSocket() as SSLSocket)
            try {
                socket.connect(InetSocketAddress(host, port), CONNECT_TIMEOUT_MS)
                socket.startHandshake()
            } catch (e: Exception) {
                runCatching { socket.close() }
                throw LinkException("Could not reach the linked device: ${e.message ?: e.javaClass.simpleName}")
            }
            LinkPeer(socket.inputStream, socket.outputStream, deviceName, tools, onClose = { reason ->
                runCatching { socket.close() }
                onClose(reason)
            }).start()
        }
}
