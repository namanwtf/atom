package atom.linked

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.net.InetAddress
import java.net.InetSocketAddress
import java.security.MessageDigest
import java.util.concurrent.CopyOnWriteArrayList
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLServerSocket
import javax.net.ssl.SSLSocket

/**
 * The link the other way round (docs/V5.md): when the phone cannot reach the computer, because the computer's
 * firewall, a VPN there or a wrong address keeps it out, the computer connects to the phone instead. While it pairs,
 * and while Linked devices is on, the phone listens on [PORT] ([DialBackListener]); the computer, while its code is
 * showing and while a linked phone is away, looks for it on its own network and dials it ([LinkListener.dial]).
 *
 * The connection is the same pinned TLS and the same link as the other way. The phone accepts only the computer whose
 * key is in the code it scanned, or one it is linked with; a computer accepts a new phone only after that phone
 * proved the code's secret, so a device that never saw the code gets in neither way.
 */
object DialBack {
    const val PORT = 47111
    const val SERVICE_TYPE = "_atomdial._tcp"

    /** How long a pairing phone waits, from the scan, for either way to work. */
    const val WAIT_MS = 40_000L

    /**
     * The name a pairing phone announces itself under on the local network (mDNS), so the computer finds it even on a
     * network it cannot sweep. Made from the code's secret: only the computer that showed the code knows which name to
     * look for, it says nothing about the phone, and it changes with every code.
     */
    fun instanceName(secret: ByteArray): String {
        val h = MessageDigest.getInstance("SHA-256").apply {
            update("atom-dial-back:".toByteArray(Charsets.UTF_8))
            update(secret)
        }.digest()
        return "atom-pair-" + Fingerprints.hex(h).take(16)
    }
}

/**
 * The phone's door for a computer that dials it ([DialBack]). Only two kinds of computer get through the TLS
 * handshake: one a pairing is waiting for ([expect], the key from the scanned code) and one this phone is linked with
 * ([linked], read on every handshake). A linked one goes to [onLinked]; everything else is closed.
 */
class DialBackListener(
    private val key: LinkKey,
    private val linked: () -> Collection<ByteArray> = { emptyList() },
    private val onLinked: (SSLSocket, ByteArray) -> Unit = { s, _ -> runCatching { s.close() } },
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val waiting = CopyOnWriteArrayList<Pair<ByteArray, CompletableDeferred<SSLSocket>>>()

    @Volatile
    private var server: SSLServerSocket? = null

    val port: Int get() = server?.localPort ?: 0

    /** Starts listening on [port], or on any free port when that one is taken (then only mDNS can point to it). */
    fun start(port: Int = DialBack.PORT, bind: InetAddress? = null): DialBackListener {
        val trust = PinnedTls.Trust { fp ->
            waiting.any { Fingerprints.same(it.first, fp) } || linked().any { Fingerprints.same(it, fp) }
        }
        val ctx = PinnedTls.context(key, trust)
        val s = try {
            open(ctx, bind, port)
        } catch (e: Exception) {
            if (port == 0) throw e
            open(ctx, bind, 0)
        }
        server = s
        scope.launch {
            while (!s.isClosed) {
                val socket = runCatching { s.accept() as SSLSocket }.getOrNull() ?: continue
                launch { take(socket) }
            }
        }
        return this
    }

    private fun open(ctx: SSLContext, bind: InetAddress?, port: Int): SSLServerSocket {
        val s = PinnedTls.configure(ctx.serverSocketFactory.createServerSocket() as SSLServerSocket)
        try {
            s.reuseAddress = true
            s.bind(InetSocketAddress(bind, port))
        } catch (e: Exception) {
            runCatching { s.close() }
            throw e
        }
        return s
    }

    private suspend fun take(socket: SSLSocket) {
        val fp = try {
            withContext(Dispatchers.IO) {
                // A device that connects and then says nothing is dropped instead of holding a connection open.
                socket.soTimeout = LinkListener.HANDSHAKE_MS
                socket.startHandshake()
                socket.soTimeout = 0
                PinnedTls.peerFingerprint(socket)
            }
        } catch (e: Exception) {
            runCatching { socket.close() }
            return
        }
        val wait = waiting.firstOrNull { Fingerprints.same(it.first, fp) && !it.second.isCompleted }
        if (wait != null && wait.second.complete(socket)) return
        if (linked().any { Fingerprints.same(it, fp) }) onLinked(socket, fp) else runCatching { socket.close() }
    }

    /** Waits for the computer with [fingerprint] to dial in, until [stopExpecting]; the socket has passed TLS. */
    fun expect(fingerprint: ByteArray): CompletableDeferred<SSLSocket> =
        CompletableDeferred<SSLSocket>().also { waiting += fingerprint to it }

    fun stopExpecting(wait: CompletableDeferred<SSLSocket>) {
        waiting.removeIf { it.second === wait }
        wait.cancel()
    }

    fun stop() {
        runCatching { server?.close() }
        waiting.forEach { it.second.cancel() }
        waiting.clear()
        scope.cancel()
    }
}
