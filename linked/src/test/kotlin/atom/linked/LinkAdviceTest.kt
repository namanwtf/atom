package atom.linked

import atom.linked.LinkAdvice.PhoneNet
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class LinkAdviceTest {
    private val mac = listOf("192.168.1.41")

    @Test
    fun aVpnOnThePhoneIsNamedFirstWithTheProtonSetting() {
        val s = LinkAdvice.unreachable(PhoneNet(vpn = true, localNet = true, addresses = listOf("192.168.1.23" to 24)), mac)
        assertTrue(s.startsWith("A VPN is on on this phone"), s)
        assertTrue(s.contains("Allow LAN connections"), s)
    }

    @Test
    fun tailscaleOnBothIsNotBlamed() {
        val s = LinkAdvice.unreachable(
            PhoneNet(vpn = true, localNet = false, addresses = listOf("100.90.1.2" to 32)),
            listOf("192.168.1.41", "100.101.2.3"),
        )
        assertFalse(s.contains("VPN is on"), s)
        assertFalse(s.contains("not on Wi-Fi"), s)
    }

    @Test
    fun noWifiIsSaid() {
        val s = LinkAdvice.unreachable(PhoneNet(vpn = false, localNet = false, addresses = emptyList()), mac)
        assertTrue(s.startsWith("This phone is not on Wi-Fi"), s)
    }

    @Test
    fun aGuestNetworkShowsBothAddresses() {
        val s = LinkAdvice.unreachable(PhoneNet(vpn = false, localNet = true, addresses = listOf("192.168.0.23" to 24)), mac)
        assertTrue(s.contains("different networks"), s)
        assertTrue(s.contains("192.168.0.23") && s.contains("192.168.1.41"), s)
    }

    @Test
    fun theSameNetworkPointsAtTheComputer() {
        val s = LinkAdvice.unreachable(PhoneNet(vpn = false, localNet = true, addresses = listOf("192.168.1.23" to 24)), mac)
        assertTrue(s.contains("firewall"), s)
        assertTrue(s.contains("one click"), s)
    }

    @Test
    fun subnetsCompareByPrefix() {
        assertTrue(LinkAdvice.sameNet("10.0.5.9", "10.0.200.1", 16))
        assertFalse(LinkAdvice.sameNet("10.0.5.9", "10.0.200.1", 24))
        assertFalse(LinkAdvice.sameNet("bad", "10.0.0.1", 24))
    }
}
