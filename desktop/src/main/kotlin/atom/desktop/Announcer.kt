package atom.desktop

import atom.linked.Fingerprints
import atom.linked.LinkDiscovery
import java.net.InetAddress
import javax.jmdns.JmDNS
import javax.jmdns.ServiceInfo

/**
 * Tells phones on the local network where this computer is now (mDNS), so a phone whose saved address is out of
 * date finds it again without a new pairing. Only the computer's key fingerprint is announced, never a name of the
 * user's or a secret; the phone still checks the key in TLS. The same listener finds a pairing phone that waits for
 * this computer to dial it ([find], [atom.linked.DialBack]).
 */
class Announcer private constructor(private val dns: JmDNS) : AutoCloseable {
    /**
     * The address and port of the service [name] of [type] (such as `_atomdial._tcp`) on this network, waiting up to
     * [timeoutMs]; null when nothing by that name answers.
     */
    fun find(type: String, name: String, timeoutMs: Long): Pair<String, Int>? = runCatching {
        val info = dns.getServiceInfo("$type.local.", name, timeoutMs) ?: return null
        val host = info.inet4Addresses.firstOrNull()?.hostAddress ?: info.hostAddresses.firstOrNull() ?: return null
        if (info.port in 1..65535) host to info.port else null
    }.getOrNull()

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
