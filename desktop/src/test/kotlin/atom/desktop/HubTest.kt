package atom.desktop

import atom.core.io.deleteTreeNoFollow
import atom.core.llm.ToolSpec
import atom.core.tool.Risk
import atom.core.tool.Tool
import atom.core.tool.ToolContext
import atom.core.tool.ToolResult
import atom.linked.DialBack
import atom.linked.DialBackListener
import atom.linked.Fingerprints
import atom.linked.LinkDialer
import atom.linked.LinkPeer
import atom.linked.LinkedDevice
import atom.linked.PairingCode
import com.google.zxing.BinaryBitmap
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.File
import java.net.InetAddress
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class HubTest {
    private val dir: File = Files.createTempDirectory("atom-desktop-test").toFile()

    @AfterTest
    fun cleanUp() {
        dir.deleteTreeNoFollow()
    }

    private val notifications = object : Tool {
        override val spec = ToolSpec("notifications_current", "What is on the phone", buildJsonObject { put("type", "object") })
        override val risk = Risk.Read
        override suspend fun run(args: JsonObject, ctx: ToolContext) = ToolResult("Bank: card used for 12.00", sensitive = true)
    }

    @Test
    fun aPhonePairsReconnectsAndItsToolsWorkFromTheComputer() = runBlocking {
        val book = PhoneBook(File(dir, "pc/phones.json"))
        val hub = Hub(DesktopKey.load(File(dir, "pc")), book, "Test computer", 0)
        try {
            val phoneKey = DesktopKey.load(File(dir, "phone"))
            val (code, paired) = hub.openPairing("127.0.0.1")
            val parsed = assertNotNull(PairingCode.parse(code.encode()))
            LinkDialer.pair(parsed, phoneKey, "Test phone", { listOf(notifications) }).close()
            assertEquals("Test phone", paired.await().name)
            assertEquals(listOf("Test phone"), book.all().map { it.name })
            assertTrue(Fingerprints.same(phoneKey.fingerprint, book.devices().single().fingerprint))

            // Reconnecting as the phone service does: only the computer's key is accepted, and no code is needed.
            val phone = LinkDialer.connect("127.0.0.1", hub.port, LinkedDevice("Test computer", hub.fingerprint), phoneKey, "Test phone", { listOf(notifications) })
            val (name, peer) = assertNotNull(hub.phone(timeoutMs = 5_000))
            assertEquals("Test phone", name)
            val tool = peer.remoteTools("").single()
            val r = runTool(tool, JsonObject(emptyMap())) { false }
            assertEquals("Bank: card used for 12.00", r.text)
            assertTrue(r.sensitive)
            phone.close()

            // A saved book survives a restart.
            assertEquals(listOf("Test phone"), PhoneBook(File(dir, "pc/phones.json")).all().map { it.name })
            // The same key is loaded again, not a new one.
            assertTrue(Fingerprints.same(hub.fingerprint, DesktopKey.load(File(dir, "pc")).fingerprint))
        } finally {
            hub.stop()
        }
    }

    @Test
    fun whenThePhoneCannotGetInTheComputerDialsItToPairAndLaterToReconnect() = runBlocking {
        val book = PhoneBook(File(dir, "pc/phones.json"))
        val phoneKey = DesktopKey.load(File(dir, "phone"))
        val calls = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val phoneSide = CopyOnWriteArrayList<LinkPeer>()
        // What the phone has saved: nothing until it paired, then this computer's key.
        val linkedTo = java.util.concurrent.atomic.AtomicReference<ByteArray?>(null)
        val back = DialBackListener(phoneKey, linked = { listOfNotNull(linkedTo.get()) }, onLinked = { socket, _ ->
            calls.launch { runCatching { LinkDialer.accepted(socket, "Test phone", { listOf(notifications) }) }.onSuccess { phoneSide += it } }
        }).start(0, InetAddress.getLoopbackAddress())
        // Where the pairing phone is found on the network (mDNS or the sweep); tests give the address straight away.
        val places = object : PhonePlaces {
            override suspend fun find(secret: ByteArray?, ports: Set<Int>): List<Pair<String, Int>> =
                if (secret != null) listOf("127.0.0.1" to back.port) else emptyList()
        }
        val hub = Hub(DesktopKey.load(File(dir, "pc")), book, "Test computer", 0, places = places, awayGapMs = 500)
        try {
            val closedPort = java.net.ServerSocket(0).use { it.localPort }
            val (code, paired) = hub.openPairing("127.0.0.1")
            // As behind the Mac's firewall: nothing answers where the code says the computer is.
            val blocked = assertNotNull(PairingCode.parse(code.encode())).copy(port = closedPort)
            val phone = LinkDialer.pairAt(blocked, phoneKey, "Test phone", { listOf(notifications) }, back = back)
            assertTrue(phone.dialledBack)
            assertEquals("Test phone", withTimeout(5_000) { paired.await() }.name)
            assertTrue(hub.pairedByDialling)
            phone.peer.close("paired")
            linkedTo.set(hub.fingerprint)

            // The phone said where it waits: the computer keeps that for when the phone is away.
            val saved = book.all().single()
            assertEquals("127.0.0.1", saved.host)
            assertEquals(back.port, saved.backPort)

            // Later the phone still cannot get in; the computer dials it at that address, with no code.
            val (name, peer) = assertNotNull(hub.phone(timeoutMs = 10_000))
            assertEquals("Test phone", name)
            assertTrue(peer.outgoing)
            val r = runTool(peer.remoteTools("").single(), JsonObject(emptyMap())) { false }
            assertEquals("Bank: card used for 12.00", r.text)
            // While connected it is not dialled again.
            delay(1_500)
            assertEquals(1, phoneSide.size)
            assertTrue(!peer.closed)
        } finally {
            hub.stop()
            back.stop()
            calls.cancel()
        }
    }

    @Test
    fun theComputerLooksForAWaitingPhoneOnlyOnItsOwnSmallNetwork() = runBlocking {
        val hosts = NearbyPhones.around("192.168.1.41", 24)
        assertEquals(253, hosts.size)
        assertTrue("192.168.1.41" !in hosts && "192.168.1.0" !in hosts && "192.168.1.255" !in hosts)
        assertTrue("192.168.1.1" in hosts && "192.168.1.254" in hosts)
        // A big office network is cut to the addresses around this computer.
        assertEquals(NearbyPhones.around("10.63.101.15", 24), NearbyPhones.around("10.63.101.15", 16))
        assertEquals(listOf("10.0.0.2"), NearbyPhones.around("10.0.0.1", 30))
        assertTrue(NearbyPhones.around("10.0.0.1", 32).isEmpty())
        assertTrue(NearbyPhones.around("fe80::1", 64).isEmpty())

        // While a code shows, every round tries the phone's port on each address, and the addresses given.
        val near = NearbyPhones({ null }, hosts = { listOf("192.168.1.7") }, extra = listOf("127.0.0.1" to 5000))
        assertEquals(listOf("127.0.0.1" to 5000, "192.168.1.7" to DialBack.PORT), near.find(ByteArray(16), emptySet()))
        assertEquals(listOf("127.0.0.1" to 5000, "192.168.1.7" to DialBack.PORT), near.find(ByteArray(16), emptySet()))
        // For a linked phone that is away, the network is swept once, then not again for a while.
        val away = NearbyPhones({ null }, hosts = { listOf("192.168.1.7") })
        assertEquals(listOf("192.168.1.7" to DialBack.PORT), away.find(null, setOf(DialBack.PORT)))
        assertTrue(away.find(null, setOf(DialBack.PORT)).isEmpty())
        assertTrue(away.find(null, emptySet()).isEmpty())
    }

    @Test
    fun homeAddressesComeFirstThenVpnThenVirtualAdapters() {
        fun ip(vararg b: Int) = ByteArray(4) { b[it].toByte() }
        val home = Hub.rank("wlan0 Wi-Fi", ip(192, 168, 1, 20))!!
        val office = Hub.rank("Ethernet", ip(10, 63, 101, 15))!!
        val tailscale = Hub.rank("tailscale0", ip(100, 101, 2, 3))!!
        val wsl = Hub.rank("vEthernet (WSL)", ip(172, 22, 0, 1))!!
        val docker = Hub.rank("docker0", ip(172, 17, 0, 1))!!
        assertTrue(home < tailscale && office < tailscale, "real adapters first")
        assertTrue(tailscale < wsl && tailscale < docker, "VPN before virtual adapters")
        assertNull(Hub.rank("lo", ip(127, 0, 0, 1)))
        assertNull(Hub.rank("eth0", ip(169, 254, 3, 4)))
        assertTrue(Hub.localAddresses().size <= 1 + atom.linked.PairingCode.MAX_ALSO)
    }

    @Test
    fun theTerminalQrCodeReadsBackAsTheCode() {
        val text = "atom-link:1?h=192.168.1.20&p=47110&s=AAAAAAAAAAAAAAAAAAAAAA&f=" + "A".repeat(43) + "&n=Desk"
        val lines = TerminalQr.render(text, ansi = false).trimEnd('\n').split('\n')
        val w = lines.maxOf { it.length }
        val h = lines.size * 2
        val scale = 4
        val pixels = IntArray(w * scale * h * scale)
        for (y in 0 until h) for (x in 0 until w) {
            val ch = lines[y / 2].getOrElse(x) { ' ' }
            val dark = when (ch) {
                '█' -> true
                '▀' -> y % 2 == 0
                '▄' -> y % 2 == 1
                else -> false
            }
            for (dy in 0 until scale) for (dx in 0 until scale) {
                pixels[(y * scale + dy) * w * scale + x * scale + dx] = if (dark) 0xFF000000.toInt() else 0xFFFFFFFF.toInt()
            }
        }
        val bitmap = BinaryBitmap(HybridBinarizer(RGBLuminanceSource(w * scale, h * scale, pixels)))
        assertEquals(text, QRCodeReader().decode(bitmap).text)
    }
}
