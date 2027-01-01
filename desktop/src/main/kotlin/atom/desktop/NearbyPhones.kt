package atom.desktop

import atom.linked.DialBack
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.Inet4Address
import java.net.NetworkInterface

/** Where this computer looks for a phone that waits for this computer to dial it ([DialBack]). */
interface PhonePlaces {
    /**
     * Addresses to try: for the pairing code showing now ([secret], null when none) and for linked phones that are
     * away and wait on [ports].
     */
    suspend fun find(secret: ByteArray?, ports: Set<Int>): List<Pair<String, Int>>
}

/**
 * The phone on this computer's own network: a pairing phone announces itself under a name made from the code's secret
 * (mDNS, through [mdns]), and any waiting phone answers on its port, so every address of this computer's home or office
 * network is tried ([hosts]). Only a small network is swept, 254 addresses at most around each of this computer's
 * own; while a code shows every round, otherwise once every [AWAY_SWEEP_MS]. [extra] are always tried.
 */
class NearbyPhones(
    private val mdns: () -> Announcer?,
    private val hosts: () -> List<String> = ::sweepHosts,
    private val extra: List<Pair<String, Int>> = emptyList(),
) : PhonePlaces {
    @Volatile
    private var lastSweep = 0L

    override suspend fun find(secret: ByteArray?, ports: Set<Int>): List<Pair<String, Int>> = withContext(Dispatchers.IO) {
        val out = LinkedHashSet(extra)
        if (secret != null) mdns()?.find(DialBack.SERVICE_TYPE, DialBack.instanceName(secret), MDNS_MS)?.let { out += it }
        val sweep = if (secret != null) ports + DialBack.PORT else ports
        val now = System.currentTimeMillis()
        if (sweep.isNotEmpty() && (secret != null || now - lastSweep >= AWAY_SWEEP_MS)) {
            lastSweep = now
            val all = hosts()
            sweep.forEach { port -> all.forEach { out += it to port } }
        }
        out.toList()
    }

    companion object {
        const val AWAY_SWEEP_MS = 3 * 60_000L
        const val MDNS_MS = 1_500L
        private const val MAX_NETWORKS = 3

        /**
         * The other addresses of this computer's home or office networks (private addresses on real adapters, not a
         * VPN or a virtual one), at most 254 around each address.
         */
        fun sweepHosts(): List<String> = runCatching {
            NetworkInterface.getNetworkInterfaces().toList()
                .filter { it.isUp && !it.isLoopback }
                .flatMap { nic ->
                    nic.interfaceAddresses.mapNotNull { ia ->
                        val a = ia.address as? Inet4Address ?: return@mapNotNull null
                        val rank = Hub.rank(nic.name + " " + (nic.displayName ?: ""), a.address)
                        if (rank == null || rank > 1) null else a.hostAddress to ia.networkPrefixLength.toInt()
                    }
                }
                .distinct()
                .take(MAX_NETWORKS)
                .flatMap { (ip, prefix) -> around(ip, prefix) }
                .distinct()
        }.getOrDefault(emptyList())

        /**
         * The other hosts of [ip]'s network of [prefix] bits; a network bigger than 256 addresses is cut to the 256
         * around [ip]. Empty for a network with no other host, or an address that is not IPv4.
         */
        fun around(ip: String, prefix: Int): List<String> {
            val parts = ip.split('.').map { it.toIntOrNull() ?: return emptyList() }
            if (parts.size != 4 || parts.any { it !in 0..255 }) return emptyList()
            val p = prefix.coerceAtLeast(24)
            if (p > 30) return emptyList()
            val self = parts.fold(0L) { acc, b -> (acc shl 8) or b.toLong() }
            val size = 1L shl (32 - p)
            val net = self and (size - 1).inv() and 0xffffffffL
            return (1L until size - 1).map { net + it }.filter { it != self }.map { v ->
                "${(v shr 24) and 0xff}.${(v shr 16) and 0xff}.${(v shr 8) and 0xff}.${v and 0xff}"
            }
        }
    }
}
