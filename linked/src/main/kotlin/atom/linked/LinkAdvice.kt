package atom.linked

/**
 * Why the phone could not reach the computer, said from what the phone knows about its own network, with what to do.
 * The plain "could not reach" text only lists what was tried; this names the usual causes: a VPN on the phone that
 * sends the connection away from the home network, no Wi-Fi, or the phone and the computer on different networks.
 */
object LinkAdvice {
    /**
     * The phone's network when pairing failed: whether a VPN is on, whether it is on Wi-Fi (or Ethernet), and its own
     * IPv4 addresses on that network with their prefix length (24 for 192.168.1.x).
     */
    data class PhoneNet(val vpn: Boolean, val localNet: Boolean, val addresses: List<Pair<String, Int>>)

    /** What to tell the person when no address of the computer ([hosts]) answered. */
    fun unreachable(net: PhoneNet?, hosts: List<String>): String {
        val tried = "Tried ${hosts.joinToString(", ")}."
        if (net == null) return generic(tried)
        // Tailscale and similar give both ends a 100.64/10 address: reachable over the VPN, so a VPN is not the problem.
        val overTailscale = hosts.any(::cgnat) && net.addresses.any { cgnat(it.first) }
        return when {
            net.vpn && !overTailscale ->
                "A VPN is on on this phone, so the connection goes through the VPN instead of your home network. In the " +
                    "VPN app turn on Allow LAN connections (in Proton VPN: Settings > Advanced > Allow LAN connections), or " +
                    "pause the VPN, then scan the code again. $tried"
            !net.localNet && !overTailscale ->
                "This phone is not on Wi-Fi. Connect it to the same Wi-Fi as the computer, then scan the code again. $tried"
            net.addresses.isNotEmpty() && hosts.none { h -> net.addresses.any { (a, p) -> sameNet(a, h, p) } } && !overTailscale ->
                "The phone (${net.addresses.first().first}) and the computer (${hosts.first()}) are on different networks, " +
                    "for example a guest Wi-Fi or a second router. Put both on the same Wi-Fi, then make a new code on the " +
                    "computer and scan it. $tried"
            else ->
                "The phone is on the computer's network, but the computer did not answer. Keep ATOM open on the " +
                    "computer: next to the code it shows what blocks the phone (the Mac or Windows firewall, or a VPN " +
                    "there) and can let ATOM through the firewall with one click. A guest Wi-Fi can also keep devices " +
                    "apart. $tried"
        }
    }

    private fun generic(tried: String) =
        "The phone could not reach the computer. Put both on the same Wi-Fi, keep ATOM open on the computer and check " +
            "what it shows next to the code. $tried"

    /** Whether [a] and [b] are on the same IPv4 network of [prefix] bits. */
    fun sameNet(a: String, b: String, prefix: Int): Boolean {
        val x = v4(a) ?: return false
        val y = v4(b) ?: return false
        val p = prefix.coerceIn(8, 32)
        val mask = if (p == 32) -1 else (-1 shl (32 - p))
        return (x and mask) == (y and mask)
    }

    private fun cgnat(ip: String): Boolean {
        val v = v4(ip) ?: return false
        return (v ushr 24) == 100 && ((v ushr 16) and 0xff) in 64..127
    }

    private fun v4(s: String): Int? {
        val p = s.split('.')
        if (p.size != 4) return null
        var v = 0
        for (part in p) {
            val n = part.toIntOrNull() ?: return null
            if (n !in 0..255) return null
            v = (v shl 8) or n
        }
        return v
    }
}
