package atom.app.linked

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.util.Log
import atom.linked.DialBack
import atom.linked.DialBackListener
import atom.linked.Fingerprints
import javax.net.ssl.SSLSocket

/**
 * Where a computer dials this phone when the phone cannot reach it ([DialBack]): one listener on [DialBack.PORT], open
 * while a pairing runs and while Linked devices is on. It lets in only the computer from the code being paired and
 * the computers this phone is linked with (their keys, checked in TLS); a linked one goes to [onLinked].
 */
internal object PhoneInbox {
    private const val TAG = "PhoneInbox"
    private var listener: DialBackListener? = null
    private var users = 0

    /** Set by [LinkedService] while it runs: a linked computer dialled in. Without it the call is closed. */
    @Volatile
    var onLinked: ((SSLSocket, ByteArray) -> Unit)? = null

    /** Opens the door (or shares the open one); null when it cannot listen. Each open needs one [release]. */
    @Synchronized
    fun open(context: Context): DialBackListener? {
        val app = context.applicationContext
        val l = listener ?: runCatching {
            DialBackListener(
                PhoneKey.get(),
                linked = { LinkedStore.get(app).let { s -> if (s.on) s.computers.mapNotNull { Fingerprints.fromHex(it.fingerprint) } else emptyList() } },
                onLinked = { socket, fp -> onLinked?.invoke(socket, fp) ?: runCatching { socket.close() } },
            ).start()
        }.onFailure { Log.w(TAG, "cannot wait for a computer's call: ${it.javaClass.simpleName}") }.getOrNull() ?: return null
        listener = l
        users++
        return l
    }

    @Synchronized
    fun release() {
        if (users > 0) users--
        if (users == 0) {
            listener?.stop()
            listener = null
        }
    }

    /**
     * Tells the computer showing the code, over mDNS, where this phone waits for its call, under a name only that
     * computer can know ([DialBack.instanceName]). Close to stop; null when the network does not allow it.
     */
    fun announce(context: Context, name: String, port: Int): AutoCloseable? {
        val nsd = context.getSystemService(NsdManager::class.java) ?: return null
        val info = NsdServiceInfo().also {
            it.serviceName = name
            it.serviceType = DialBack.SERVICE_TYPE
            it.port = port
        }
        val registration = object : NsdManager.RegistrationListener {
            override fun onServiceRegistered(serviceInfo: NsdServiceInfo) {}
            override fun onRegistrationFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {}
            override fun onServiceUnregistered(serviceInfo: NsdServiceInfo) {}
            override fun onUnregistrationFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {}
        }
        if (runCatching { nsd.registerService(info, NsdManager.PROTOCOL_DNS_SD, registration) }.isFailure) return null
        return AutoCloseable { runCatching { nsd.unregisterService(registration) } }
    }
}
