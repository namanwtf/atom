package atom.desktop

import java.io.File
import java.net.Inet4Address
import java.net.NetworkInterface
import java.util.concurrent.TimeUnit

/**
 * Why a phone may not reach this computer, found on the computer itself: the system firewall keeping ATOM's link port
 * closed, or a VPN that keeps devices on the home network out. Each problem says what to do in plain words, and a
 * firewall problem can be fixed from the window with one click (the system asks for the computer's password).
 */
data class NetCheck(val addresses: List<String>, val problems: List<Problem>) {
    val ok: Boolean get() = problems.isEmpty()

    data class Problem(val title: String, val detail: String, val fix: Fix? = null)

    enum class Fix { MacFirewall, WindowsFirewall }
}

/** A network adapter as the check sees it: its name and its IPv4 addresses. */
data class Nic(val name: String, val ipv4: List<String>)

/**
 * Runs the checks. Everything outside the JVM comes in through [run] (a command and its arguments; its exit code and
 * output, or null when it could not start) and [nics], so the checks are tested without a firewall.
 */
class NetChecker(
    private val os: String = System.getProperty("os.name").orEmpty(),
    private val appPath: String? = currentApp(),
    private val run: (List<String>) -> Pair<Int, String>? = ::exec,
    private val nics: () -> List<Nic> = ::systemNics,
    private val addresses: () -> List<String> = Hub::localAddresses,
) {
    private val mac get() = os.lowercase().startsWith("mac")
    private val windows get() = os.lowercase().startsWith("win")

    fun check(): NetCheck {
        val found = mutableListOf<NetCheck.Problem>()
        val addrs = addresses()
        if (addrs.isEmpty()) {
            found += NetCheck.Problem(
                "This computer is not on a network",
                "Connect it to the same Wi-Fi as your phone, then make a new code.",
            )
        }
        when {
            mac -> macFirewall()?.let { found += it }
            windows -> windowsFirewall()?.let { found += it }
        }
        vpn()?.let { found += it }
        return NetCheck(addrs, found)
    }

    /** Lets ATOM through the firewall; the system asks for the password. Returns what happened, in plain words. */
    fun fix(fix: NetCheck.Fix): String {
        val app = appPath ?: return "ATOM could not tell where it is installed. Open it from its app icon and try again."
        return when (fix) {
            NetCheck.Fix.MacFirewall -> {
                val fw = MAC_FW
                val script = "$fw --add ${sh(app)}; $fw --unblockapp ${sh(app)}"
                val r = run(listOf("osascript", "-e", "do shell script ${applescript(script)} with administrator privileges"))
                when {
                    r == null -> "macOS did not run the change. Open System Settings > Network > Firewall > Options and set ATOM to Allow incoming connections."
                    r.first != 0 && r.second.contains("-128") -> "Nothing changed: the password window was closed."
                    r.first != 0 -> "macOS did not make the change (${r.second.trim().take(120)}). Open System Settings > Network > Firewall > Options and set ATOM to Allow incoming connections."
                    else -> "ATOM may now accept your phone through the Mac's firewall. Scan the code again."
                }
            }
            NetCheck.Fix.WindowsFirewall -> {
                // A Cancel on Windows' own question leaves a blocking rule for the app, and blocking rules win, so
                // ATOM's rules are replaced, not added to.
                val cmd = "netsh advfirewall firewall delete rule name=all program=\"$app\" & " +
                    "netsh advfirewall firewall add rule name=\"$WIN_RULE\" dir=in action=allow program=\"$app\" profile=private,domain enable=yes"
                val ps = "Start-Process -Verb RunAs -Wait -WindowStyle Hidden cmd -ArgumentList '/c ${cmd.replace("'", "''")}'"
                val r = run(listOf("powershell", "-NoProfile", "-Command", ps))
                when {
                    r == null || r.first != 0 -> "Windows did not make the change. Open Windows Security > Firewall > Allow an app through firewall and tick ATOM for Private networks."
                    else -> "ATOM may now accept your phone through Windows' firewall. Scan the code again."
                }
            }
        }
    }

    private fun macFirewall(): NetCheck.Problem? {
        val state = run(listOf(MAC_FW, "--getglobalstate"))?.second ?: return null
        if (!onIn(state)) return null
        val blockAll = run(listOf(MAC_FW, "--getblockall"))?.second.orEmpty()
        if (Regex("block all[^\\n]*\\b(enabled|on)\\b", RegexOption.IGNORE_CASE).containsMatchIn(blockAll) &&
            !blockAll.contains("disabled", ignoreCase = true)
        ) {
            return NetCheck.Problem(
                "The Mac's firewall blocks all incoming connections",
                "Your phone cannot reach ATOM here while it does. Open System Settings > Network > Firewall > Options and turn off Block all incoming connections.",
            )
        }
        val app = appPath ?: return null
        val permitted = run(listOf(MAC_FW, "--getappblocked", app))?.second.orEmpty()
        if (permitted.contains("permitted", ignoreCase = true)) return null
        return NetCheck.Problem(
            "The Mac's firewall may keep your phone out",
            "The firewall is on and ATOM is not on its list of allowed apps yet.",
            NetCheck.Fix.MacFirewall,
        )
    }

    private fun windowsFirewall(): NetCheck.Problem? {
        val state = run(listOf("netsh", "advfirewall", "show", "currentprofile", "state"))?.second ?: return null
        if (!Regex("State\\s+ON", RegexOption.IGNORE_CASE).containsMatchIn(state)) return null
        val rule = run(listOf("netsh", "advfirewall", "firewall", "show", "rule", "name=$WIN_RULE"))
        if (rule != null && rule.first == 0 && rule.second.contains("Allow", ignoreCase = true)) return null
        return NetCheck.Problem(
            "Windows' firewall may keep your phone out",
            "ATOM is not allowed through it yet, or it was refused the first time Windows asked.",
            NetCheck.Fix.WindowsFirewall,
        )
    }

    /** A VPN tunnel with a private address (Tailscale's 100.64/10 is fine: a phone on it can reach this computer). */
    private fun vpn(): NetCheck.Problem? {
        val tunnel = nics().firstOrNull { n ->
            TUNNEL.containsMatchIn(n.name) && n.ipv4.any { ip -> !ip.startsWith("169.254.") && !cgnat(ip) }
        } ?: return null
        return NetCheck.Problem(
            "A VPN is on on this computer",
            "A VPN such as Proton VPN can keep your phone out (${tunnel.name}). In the VPN app turn on Allow LAN connections, or pause it while you pair.",
        )
    }

    companion object {
        const val MAC_FW = "/usr/libexec/ApplicationFirewall/socketfilterfw"
        const val WIN_RULE = "ATOM link"
        private val TUNNEL = Regex("^(utun|ipsec|ppp|tun|tap|wg|proton|nordlynx)", RegexOption.IGNORE_CASE)

        private fun onIn(s: String) = Regex("\\b(enabled|state = 1|state = 2)\\b", RegexOption.IGNORE_CASE).containsMatchIn(s) &&
            !s.contains("disabled", ignoreCase = true)

        private fun cgnat(ip: String): Boolean {
            val p = ip.split('.').mapNotNull { it.toIntOrNull() }
            return p.size == 4 && p[0] == 100 && p[1] in 64..127
        }

        private fun sh(s: String) = "'" + s.replace("'", "'\\''") + "'"
        private fun applescript(s: String) = "\"" + s.replace("\\", "\\\\").replace("\"", "\\\"") + "\""

        /**
         * Where this copy of ATOM is, as the firewall knows it: the .app bundle on a Mac, the .exe on Windows; null
         * when it runs from a plain Java (the zip), where there is no app to allow.
         */
        fun currentApp(): String? {
            val cmd = ProcessHandle.current().info().command().orElse(null) ?: return null
            val app = Regex("^(.*?\\.app)/Contents/").find(cmd)?.groupValues?.get(1)
            return when {
                app != null -> app
                cmd.endsWith(".exe", ignoreCase = true) && !File(cmd).name.equals("java.exe", ignoreCase = true) &&
                    !File(cmd).name.equals("javaw.exe", ignoreCase = true) -> cmd
                else -> null
            }
        }

        private fun exec(argv: List<String>): Pair<Int, String>? = runCatching {
            val p = ProcessBuilder(argv).redirectErrorStream(true).start()
            p.outputStream.close()
            val out = p.inputStream.bufferedReader().readText()
            if (!p.waitFor(120, TimeUnit.SECONDS)) {
                p.destroyForcibly()
                return null
            }
            p.exitValue() to out
        }.getOrNull()

        private fun systemNics(): List<Nic> = runCatching {
            NetworkInterface.getNetworkInterfaces().toList().filter { it.isUp && !it.isLoopback }.map { n ->
                Nic(n.name, n.inetAddresses.toList().filterIsInstance<Inet4Address>().map { it.hostAddress })
            }
        }.getOrDefault(emptyList())
    }
}
