package atom.linked

import atom.core.tool.Tool
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.security.SecureRandom
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import javax.net.ssl.SSLContext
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
 * When a phone cannot reach this computer, the computer can dial the phone instead ([dial], [DialBack]); that
 * connection goes through the same checks.
 *
 * @param known the devices already linked; read on every handshake, so a removed device is refused at once.
 * @param onPaired a new device proved the code; save it (the code is then used up).
 * @param onSeen a device said where it waits to be dialled: the address it is reached at and its port.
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
    private val onSeen: (fingerprint: ByteArray, host: String, port: Int) -> Unit = { _, _, _ -> },
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Volatile
    private var context: SSLContext? = null

    /** Whether the last phone that paired did so on a connection this computer opened ([dial]). */
    @Volatile
    var pairedByDialling = false
        private set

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
        context = ctx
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
        admit(socket, fp, outgoing = false)
    }

    /** A device past the TLS handshake: linked, or new and let in only to prove the code. False when it was closed. */
    private fun admit(socket: SSLSocket, fp: ByteArray, outgoing: Boolean): Boolean {
        val linked = known().any { Fingerprints.same(it.fingerprint, fp) }
        // An unknown device is let in only to prove the code's secret, and only while the code is showing.
        val code = if (linked) null else secret?.takeIf { pairingOpen() }
        if (!linked && code == null) {
            runCatching { socket.close() }
            return false
        }
        val host = socket.inetAddress?.hostAddress
        val proven = AtomicBoolean(false)
        val peer = LinkPeer(
            socket.inputStream, socket.outputStream, deviceName, tools,
            pairing = code,
            onClose = { runCatching { socket.close() } },
            onPaired = { name ->
                proven.set(true)
                secret = null
                pairedByDialling = outgoing
                onPaired(LinkedDevice(name ?: "Phone", fp))
            },
            onSetup = if (linked) onSetup?.let { h -> { setup: LinkSetup -> h(fp, setup) } } else null,
            onBackPort = { port -> if (host != null) onSeen(fp, host, port) },
            outgoing = outgoing,
        )
        onPeer(peer, fp, code != null)
        peer.start()
        // A new device that says nothing (or anything but the code) does not keep a connection open.
        if (code != null) {
            scope.launch {
                delay(PROOF_MS)
                if (!proven.get()) peer.close("the code was not proven in time")
            }
        }
        return true
    }

    /**
     * Connects to a device waiting at [host]:[port] to be dialled ([DialBack]). It gets the same checks as a device
     * that connects here: a linked one, or a new one that must prove the code showing now. [skip] drops a device right
     * after the handshake, before anything is said (a phone that is connected already). True when a link started.
     */
    suspend fun dial(host: String, port: Int, skip: (ByteArray) -> Boolean = { false }): Boolean {
        val ctx = context ?: return false
        val socket = withContext(Dispatchers.IO) {
            val plain = Socket()
            try {
                plain.connect(InetSocketAddress(host, port), DIAL_CONNECT_MS)
                val s = PinnedTls.configure(ctx.socketFactory.createSocket(plain, host, port, true) as SSLSocket)
                s.soTimeout = DIAL_HANDSHAKE_MS
                s.startHandshake()
                s.soTimeout = 0
                s
            } catch (e: Exception) {
                runCatching { plain.close() }
                null
            }
        } ?: return false
        val fp = runCatching { PinnedTls.peerFingerprint(socket) }.getOrNull()
        if (fp == null || skip(fp)) {
            runCatching { socket.close() }
            return false
        }
        return admit(socket, fp, outgoing = true)
    }

    /** [dial]s every one of [targets], [parallel] at a time; returns how many links started. */
    suspend fun dialAll(targets: Collection<Pair<String, Int>>, parallel: Int = DIAL_PARALLEL, skip: (ByteArray) -> Boolean = { false }): Int =
        coroutineScope {
            val gate = Semaphore(parallel)
            targets.distinct().map { (h, p) ->
                async(Dispatchers.IO) { gate.withPermit { runCatching { dial(h, p, skip) }.getOrDefault(false) } }
            }.awaitAll().count { it }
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

        /** Dialling a device on the local network: it answers in far less, or it is not there. */
        const val DIAL_CONNECT_MS = 1_500
        const val DIAL_HANDSHAKE_MS = 5_000
        const val DIAL_PARALLEL = 64

        /** How long a new device has to prove the code once its connection is up. */
        const val PROOF_MS = 30_000L
    }
}

/**
 * The connecting end, on the phone: pairs from a scanned code, or reconnects to a linked computer. With a
 * [DialBackListener] it also takes the computer's call when the phone cannot reach the computer ([DialBack]).
 */
object LinkDialer {
    const val CONNECT_TIMEOUT_MS = 10_000
    private const val REFUSED = "The computer at"

    /** How [unreachable]'s text starts, so the phone can replace it with advice about its own network. */
    const val UNREACHABLE = "The phone could not reach the computer"

    /** Connects to the computer in [code], trusting only the key the code names, and proves its secret. */
    suspend fun pair(code: PairingCode, key: LinkKey, deviceName: String, tools: () -> List<Tool>, onClose: (String) -> Unit = {}): LinkPeer =
        pairAt(code, key, deviceName, tools, onClose).peer

    /**
     * A pairing connection and the address of the computer's that answered (kept for reconnecting). [dialledBack]:
     * the computer dialled this phone, so [host] is only the code's first address.
     */
    class Paired(val peer: LinkPeer, val host: String, val dialledBack: Boolean = false)

    /**
     * Like [pair], trying every address in the code at once; the first that answers with the computer's key wins and
     * the others are dropped. The key is pinned, so a wrong address cannot pretend to be the computer.
     *
     * With [back] the computer may also dial this phone, at the same time: whichever way works first is used, and
     * when no address of the computer answers the phone keeps waiting for the computer's call, up to [backWaitMs] from
     * the start ([onWaiting] is told once it is only waiting). Either way the computer must have the key in the code
     * and the phone proves the code's secret on the link, exactly as when the phone dials.
     */
    suspend fun pairAt(
        code: PairingCode,
        key: LinkKey,
        deviceName: String,
        tools: () -> List<Tool>,
        onClose: (String) -> Unit = {},
        back: DialBackListener? = null,
        onWaiting: () -> Unit = {},
        backWaitMs: Long = DialBack.WAIT_MS,
    ): Paired {
        val trust = PinnedTls.Trust.only(code.fingerprint)
        val found = if (back == null) {
            val (peer, host) = openFirst(code.hosts, code.port, trust, key, deviceName, tools, onClose, null)
            Paired(peer, host)
        } else {
            eitherWay(code, trust, key, deviceName, tools, onClose, back, onWaiting, backWaitMs)
        }
        val peer = found.peer
        try {
            peer.pair(code.secret)
            peer.initialize()
        } catch (e: Exception) {
            peer.close("pairing failed")
            throw e
        }
        return found
    }

    /** The phone dials the computer and waits for the computer's call at once; the first link that comes up wins. */
    private suspend fun eitherWay(
        code: PairingCode,
        trust: PinnedTls.Trust,
        key: LinkKey,
        deviceName: String,
        tools: () -> List<Tool>,
        onClose: (String) -> Unit,
        back: DialBackListener,
        onWaiting: () -> Unit,
        backWaitMs: Long,
    ): Paired {
        val call = back.expect(code.fingerprint)
        val first = CompletableDeferred<Paired>()
        val forward = AtomicReference<Exception?>(null)
        // Blocking connects cannot be cancelled, so both ways run outside the caller; a late link is closed.
        val attempts = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        attempts.launch {
            try {
                val (peer, host) = openFirst(code.hosts, code.port, trust, key, deviceName, tools, onClose, back.port)
                if (!first.complete(Paired(peer, host))) peer.close("the computer connected the other way first")
            } catch (e: Exception) {
                forward.set(e)
                // The computer answered and refused this phone (the code ran out): its call would not help.
                if (e is LinkException && e.message?.startsWith(REFUSED) == true) first.completeExceptionally(e) else onWaiting()
            }
        }
        attempts.launch {
            val socket = try {
                call.await()
            } catch (e: Exception) {
                return@launch
            }
            val peer = peerOn(socket, deviceName, tools, onClose, back.port, outgoing = false)
            if (!first.complete(Paired(peer, code.host, dialledBack = true))) peer.close("the phone reached the computer first")
        }
        try {
            withTimeoutOrNull(backWaitMs) { first.await() }?.let { return it }
            val why = forward.get() ?: unreachable(code.hosts, code.port)
            // From now on a link that comes up late is closed, not kept.
            if (first.completeExceptionally(why)) throw why
            return first.await()
        } finally {
            back.stopExpecting(call)
        }
    }

    /** Connects to [host]:[port] and accepts only [device]'s key. [backPort]: where this phone takes the computer's call. */
    suspend fun connect(
        host: String,
        port: Int,
        device: LinkedDevice,
        key: LinkKey,
        deviceName: String,
        tools: () -> List<Tool>,
        backPort: Int? = null,
        /** The computer asks for this phone's AI setup: ask the person on the phone; returns what was done. */
        onSetupAsk: (suspend () -> String)? = null,
        onClose: (String) -> Unit = {},
    ): LinkPeer {
        val peer = open(host, port, PinnedTls.Trust.only(device.fingerprint), key, deviceName, tools, onClose, backPort, onSetupAsk)
        try {
            peer.initialize()
        } catch (e: Exception) {
            peer.close("connect failed")
            throw e
        }
        return peer
    }

    /**
     * A linked computer dialled this phone ([DialBackListener] checked its key): the link starts as if the phone had
     * dialled it, with the same messages.
     */
    suspend fun accepted(
        socket: SSLSocket,
        deviceName: String,
        tools: () -> List<Tool>,
        backPort: Int? = null,
        onSetupAsk: (suspend () -> String)? = null,
        onClose: (String) -> Unit = {},
    ): LinkPeer {
        val peer = peerOn(socket, deviceName, tools, onClose, backPort, outgoing = false, onSetupAsk = onSetupAsk)
        try {
            withTimeout(LinkListener.HANDSHAKE_MS.toLong()) { peer.initialize() }
        } catch (e: Exception) {
            peer.close("connect failed")
            throw e
        }
        return peer
    }

    private fun peerOn(
        socket: SSLSocket,
        deviceName: String,
        tools: () -> List<Tool>,
        onClose: (String) -> Unit,
        backPort: Int?,
        outgoing: Boolean,
        onSetupAsk: (suspend () -> String)? = null,
    ): LinkPeer =
        LinkPeer(socket.inputStream, socket.outputStream, deviceName, tools, onClose = { reason ->
            runCatching { socket.close() }
            onClose(reason)
        }, backPort = backPort, outgoing = outgoing, onSetupAsk = onSetupAsk).start()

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
        backPort: Int?,
    ): Pair<LinkPeer, String> {
        if (hosts.size == 1) return open(hosts[0], port, trust, key, deviceName, tools, onClose, backPort) to hosts[0]
        val first = CompletableDeferred<Pair<LinkPeer, String>>()
        val left = AtomicInteger(hosts.size)
        val refused = AtomicReference<LinkException?>(null)
        val attempts = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        hosts.forEach { host ->
            attempts.launch {
                try {
                    val peer = open(host, port, trust, key, deviceName, tools, onClose, backPort)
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

    private suspend fun open(
        host: String,
        port: Int,
        trust: PinnedTls.Trust,
        key: LinkKey,
        deviceName: String,
        tools: () -> List<Tool>,
        onClose: (String) -> Unit,
        backPort: Int?,
        onSetupAsk: (suspend () -> String)? = null,
    ): LinkPeer =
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
            }, backPort = backPort, outgoing = true, onSetupAsk = onSetupAsk).start()
        }
}
