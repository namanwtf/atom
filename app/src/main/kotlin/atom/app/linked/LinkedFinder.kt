package atom.app.linked

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import atom.linked.LinkDiscovery
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull
import java.net.Inet4Address
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Finds a linked computer on the local network when its saved address no longer answers: the computer app announces
 * itself with its key's fingerprint (mDNS), and only that announcement is resolved. Runs only after a failed
 * connection, for a few seconds, so it costs no battery while the link works. The key is still checked in TLS.
 */
object LinkedFinder {
    const val FIND_MS = 6_000L

    /** The computer's current address and port, or null when it does not answer on this network. */
    suspend fun find(context: Context, fingerprintHex: String, timeoutMs: Long = FIND_MS): Pair<String, Int>? {
        val nsd = context.getSystemService(NsdManager::class.java) ?: return null
        val wanted = LinkDiscovery.instanceName(fingerprintHex)
        val result = CompletableDeferred<Pair<String, Int>?>()
        val resolving = AtomicBoolean(false)
        val discovery = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(serviceType: String) {}
            override fun onDiscoveryStopped(serviceType: String) {}
            override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) { result.complete(null) }
            override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) {}
            override fun onServiceLost(serviceInfo: NsdServiceInfo) {}
            override fun onServiceFound(serviceInfo: NsdServiceInfo) {
                if (serviceInfo.serviceName != wanted || !resolving.compareAndSet(false, true)) return
                @Suppress("DEPRECATION") // registerServiceInfoCallback needs Android 14; this works on every version.
                nsd.resolveService(serviceInfo, object : NsdManager.ResolveListener {
                    override fun onResolveFailed(info: NsdServiceInfo, errorCode: Int) { resolving.set(false) }
                    override fun onServiceResolved(info: NsdServiceInfo) {
                        val txt = info.attributes[LinkDiscovery.TXT_FINGERPRINT]?.toString(Charsets.UTF_8)
                        @Suppress("DEPRECATION")
                        val host = info.host
                        val address = (host as? Inet4Address)?.hostAddress ?: host?.hostAddress
                        if (address != null && info.port in 1..65535 && LinkDiscovery.matches(fingerprintHex, txt)) {
                            result.complete(address to info.port)
                        } else {
                            resolving.set(false)
                        }
                    }
                })
            }
        }
        if (runCatching { nsd.discoverServices(LinkDiscovery.SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, discovery) }.isFailure) return null
        return try {
            withTimeoutOrNull(timeoutMs) { result.await() }
        } finally {
            runCatching { nsd.stopServiceDiscovery(discovery) }
        }
    }
}
