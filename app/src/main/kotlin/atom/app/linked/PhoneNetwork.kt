package atom.app.linked

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import atom.linked.LinkAdvice
import java.net.Inet4Address

/** What pairing advice needs to know about this phone's network: a VPN, Wi-Fi, and its own addresses there. */
object PhoneNetwork {
    fun read(context: Context): LinkAdvice.PhoneNet? = runCatching {
        val cm = context.getSystemService(ConnectivityManager::class.java) ?: return null
        val active = cm.activeNetwork
        val vpn = active != null && cm.getNetworkCapabilities(active)?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true
        // The Wi-Fi (or Ethernet) network, even while a VPN is the active one.
        @Suppress("DEPRECATION")
        val local = cm.allNetworks.firstOrNull { n ->
            val c = cm.getNetworkCapabilities(n) ?: return@firstOrNull false
            !c.hasTransport(NetworkCapabilities.TRANSPORT_VPN) &&
                (c.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) || c.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET))
        }
        val tunnel = if (vpn) active else null
        val addresses = listOfNotNull(local, tunnel).flatMap { n ->
            cm.getLinkProperties(n)?.linkAddresses.orEmpty()
                .filter { it.address is Inet4Address }
                .map { (it.address.hostAddress ?: "") to it.prefixLength }
                .filter { it.first.isNotEmpty() }
        }
        LinkAdvice.PhoneNet(vpn = vpn, localNet = local != null, addresses = addresses)
    }.getOrNull()
}
