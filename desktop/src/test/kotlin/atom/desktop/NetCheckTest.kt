package atom.desktop

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class NetCheckTest {
    private fun checker(
        os: String,
        answers: Map<String, String>,
        nics: List<Nic> = listOf(Nic("en0", listOf("192.168.1.41"))),
        ran: MutableList<List<String>> = mutableListOf(),
        app: String? = "/Applications/ATOM.app",
    ) = NetChecker(
        os = os,
        appPath = app,
        run = { argv ->
            ran += argv
            answers.entries.firstOrNull { argv.joinToString(" ").contains(it.key) }?.let { 0 to it.value }
        },
        nics = { nics },
        addresses = { listOf("192.168.1.41") },
    )

    @Test
    fun aMacWithTheFirewallOffHasNoProblem() {
        val c = checker("Mac OS X", mapOf("--getglobalstate" to "Firewall is disabled. (State = 0)")).check()
        assertTrue(c.ok, c.problems.toString())
    }

    @Test
    fun aMacFirewallThatDoesNotListAtomOffersTheOneClickFix() {
        val c = checker(
            "Mac OS X",
            mapOf(
                "--getglobalstate" to "Firewall is enabled. (State = 1)",
                "--getblockall" to "Firewall has block all state set to disabled.",
                "--getappblocked" to "The application is not part of the firewall",
            ),
        ).check()
        assertEquals(NetCheck.Fix.MacFirewall, c.problems.single().fix)
    }

    @Test
    fun aMacFirewallThatAllowsAtomIsFine() {
        val c = checker(
            "Mac OS X",
            mapOf(
                "--getglobalstate" to "Firewall is enabled. (State = 1)",
                "--getblockall" to "Firewall has block all state set to disabled.",
                "--getappblocked" to "The application at '/Applications/ATOM.app' is permitted",
            ),
        ).check()
        assertTrue(c.ok, c.problems.toString())
    }

    @Test
    fun blockAllIncomingIsNamedWithWhereToTurnItOff() {
        val c = checker(
            "Mac OS X",
            mapOf(
                "--getglobalstate" to "Firewall is enabled. (State = 2)",
                "--getblockall" to "Firewall has block all state set to enabled.",
            ),
        ).check()
        val p = c.problems.single()
        assertEquals(null, p.fix)
        assertTrue(p.detail.contains("Block all incoming connections"))
    }

    @Test
    fun theMacFixAsksForThePasswordAndAllowsTheApp() {
        val ran = mutableListOf<List<String>>()
        val said = checker("Mac OS X", mapOf("osascript" to ""), ran = ran).fix(NetCheck.Fix.MacFirewall)
        val script = ran.single().last()
        assertTrue(script.contains("with administrator privileges"), script)
        assertTrue(script.contains("--unblockapp '/Applications/ATOM.app'"), script)
        assertTrue(said.contains("Scan the code again"), said)
    }

    @Test
    fun aVpnTunnelIsNamedButTailscaleIsNot() {
        val vpn = checker(
            "Mac OS X",
            mapOf("--getglobalstate" to "Firewall is disabled. (State = 0)"),
            nics = listOf(Nic("en0", listOf("192.168.1.41")), Nic("utun4", listOf("10.2.0.2"))),
        ).check()
        assertTrue(vpn.problems.single().title.contains("VPN"))
        val tailscale = checker(
            "Mac OS X",
            mapOf("--getglobalstate" to "Firewall is disabled. (State = 0)"),
            nics = listOf(Nic("en0", listOf("192.168.1.41")), Nic("utun3", listOf("100.101.2.3"))),
        ).check()
        assertTrue(tailscale.ok, tailscale.problems.toString())
    }

    @Test
    fun windowsWithoutAtomsRuleOffersTheFix() {
        val c = checker(
            "Windows 11",
            mapOf("currentprofile" to "Private Profile Settings:\nState                                 ON"),
            app = "C:\\Program Files\\ATOM\\ATOM.exe",
        ).check()
        assertEquals(NetCheck.Fix.WindowsFirewall, c.problems.single().fix)
    }

    @Test
    fun aVpnAddressComesAfterTheHomeOne() {
        val home = Hub.rank("en0", byteArrayOf(192.toByte(), 168.toByte(), 1, 41))!!
        val vpn = Hub.rank("utun4", byteArrayOf(10, 2, 0, 2))!!
        assertTrue(home < vpn)
    }
}
