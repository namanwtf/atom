package atom.desktop

import atom.linked.Fingerprints
import atom.linked.LinkDiscovery
import java.net.InetAddress
import javax.jmdns.JmDNS
import javax.jmdns.ServiceInfo

/**
 * Tells phones on the local network where this computer is now (mDNS), so a phone whose saved address is out of
 * date finds it again without a new pairing. Only the computer's key fingerprint is announced, never a name of the
 * user's or a secret; the phone still checks the key in TLS.
 */
class Announcer private constructor(private val dns: JmDNS) : AutoCloseable {
    override fun close() {
        runCatching { dns.unregisterAllServices() }
        runCatching { dns.close() }
    }

    companion object {
        /** Starts announcing, or returns null (and says why on standard error) when the network does not allow it. */
        fun start(address: String, port: Int, fingerprint: ByteArray): Announcer? = runCatching {
            val dns = JmDNS.create(InetAddress.getByName(address), "atom-desktop")
            val info = ServiceInfo.create(
                "${LinkDiscovery.SERVICE_TYPE}.local.",
                LinkDiscovery.instanceName(fingerprint),
                port,
                0,
                0,
                mapOf(LinkDiscovery.TXT_FINGERPRINT to Fingerprints.hex(fingerprint)),
            )
            dns.registerService(info)
            Announcer(dns)
        }.onFailure { System.err.println("ATOM: phones cannot find this computer by itself on this network (${it.message}); they use the saved address.") }
            .getOrNull()
    }
}
