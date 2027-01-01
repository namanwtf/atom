package atom.linked

import atom.core.io.deleteTreeNoFollow
import atom.core.llm.ToolSpec
import atom.core.tool.Risk
import atom.core.tool.Tool
import atom.core.tool.ToolContext
import atom.core.tool.ToolResult
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.File
import java.net.InetAddress
import java.nio.file.Files
import java.security.KeyStore
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class LinkTest {
    private val dir: File = Files.createTempDirectory("atom-link-test").toFile()
    private val pass = "test-pass".toCharArray()

    @AfterTest
    fun cleanUp() {
        dir.deleteTreeNoFollow()
    }

    /** A self-signed EC key in a PKCS12 store, made by the JDK's keytool the way a computer would. */
    private fun newKey(name: String): LinkKey {
        val f = File(dir, "$name.p12")
        val keytool = File(System.getProperty("java.home"), "bin/keytool").path
        val p = ProcessBuilder(
            keytool, "-genkeypair", "-alias", "atom", "-keyalg", "EC", "-groupname", "secp256r1", "-sigalg", "SHA256withECDSA",
            "-dname", "CN=$name", "-validity", "3650", "-storetype", "PKCS12", "-keystore", f.path,
            "-storepass", String(pass), "-keypass", String(pass),
        ).redirectErrorStream(true).start()
        val out = p.inputStream.bufferedReader().readText()
        assertEquals(0, p.waitFor(), out)
        val ks = KeyStore.getInstance("PKCS12").apply { f.inputStream().use { load(it, pass) } }
        return assertNotNull(LinkKey.of(ks, "atom", pass))
    }

    private fun fingerprint(key: LinkKey): ByteArray = key.fingerprint

    private class FakeTool(
        name: String,
        override val risk: Risk = Risk.Read,
        private val body: suspend (JsonObject, ToolContext) -> ToolResult,
    ) : Tool {
        override val spec = ToolSpec(name, "test tool $name", buildJsonObject { put("type", "object") })
        override suspend fun run(args: JsonObject, ctx: ToolContext): ToolResult = body(args, ctx)
    }

    private class Ctx(private val answer: Boolean) : ToolContext {
        val asked = CopyOnWriteArrayList<String>()
        override val taskId = "t"
        override suspend fun confirm(action: String): Boolean {
            asked += action
            return answer
        }
    }

    private val echo = FakeTool("echo") { args, _ -> ToolResult.ok("echo: " + (args["text"] as? JsonPrimitive)?.content) }

    private class Computer(
        val listener: LinkListener,
        val known: CopyOnWriteArrayList<LinkedDevice>,
        val peers: CopyOnWriteArrayList<LinkPeer>,
        val fingerprint: ByteArray,
        /** For each connection in [peers]: whether it was a pairing connection. */
        val kinds: CopyOnWriteArrayList<Boolean>,
    )

    private fun computer(tools: List<Tool>, keyName: String = "computer", onSetup: (suspend (ByteArray, LinkSetup) -> String)? = null): Computer {
        val ks = newKey(keyName)
        val known = CopyOnWriteArrayList<LinkedDevice>()
        val peers = CopyOnWriteArrayList<LinkPeer>()
        val kinds = CopyOnWriteArrayList<Boolean>()
        val listener = LinkListener(
            ks, "Test computer", { known }, { tools },
            onPeer = { peer, _, pairing ->
                peers += peer
                kinds += pairing
            },
            onPaired = { known += it },
            onSetup = onSetup,
        ).start(InetAddress.getLoopbackAddress())
        return Computer(listener, known, peers, fingerprint(ks), kinds)
    }

    @Test
    fun pairingCodeRoundTripsAndHidesItsSecret() {
        val code = PairingCode("192.168.1.20", 41234, PairingCode.newSecret(), ByteArray(32) { it.toByte() }, "Sam's laptop & desk")
        val text = code.encode()
        assertTrue(text.startsWith("atom-link:1?"))
        assertEquals(code, PairingCode.parse(text))
        assertFalse(code.toString().contains(text.substringAfter("&s=").substringBefore('&')))
        assertNull(PairingCode.parse("atom-link:2?h=a&p=1&s=AAAA&f=AAAA&n=x"))
        assertNull(PairingCode.parse("https://example.com"))
        assertNull(PairingCode.parse(text.replace("p=41234", "p=99999")))
    }

    @Test
    fun aCodeCarriesTheComputersOtherAddressesAndOldCodesStillRead() {
        val code = PairingCode("10.63.101.15", 47110, PairingCode.newSecret(), ByteArray(32), "Desk", listOf("100.101.2.3", "192.168.1.20"))
        val text = code.encode()
        assertTrue(text.contains("&a=100.101.2.3,192.168.1.20"))
        val back = PairingCode.parse(text)!!
        assertEquals(code, back)
        assertEquals(listOf("10.63.101.15", "100.101.2.3", "192.168.1.20"), back.hosts)
        // A code from an older computer has no "a" and still reads, with one address.
        val old = PairingCode.parse(text.substringBefore("&a="))!!
        assertEquals(listOf("10.63.101.15"), old.hosts)
    }

    @Test
    fun theFirstAddressThatAnswersWinsEvenWhenAnEarlierOneIsDead() = runBlocking {
        val pc = computer(listOf(echo))
        try {
            // 192.0.2.1 is a documentation address that never answers: pairing must not wait for it.
            val code = pc.listener.openPairing("192.0.2.1", alsoAt = listOf("127.0.0.1"))
            val started = System.currentTimeMillis()
            val paired = LinkDialer.pairAt(PairingCode.parse(code.encode())!!, newKey("phone"), "Test phone", { emptyList() })
            assertEquals("127.0.0.1", paired.host)
            assertTrue(System.currentTimeMillis() - started < LinkDialer.CONNECT_TIMEOUT_MS, "waited for the dead address")
            assertEquals(1, pc.known.size)
            paired.peer.close()
        } finally {
            pc.listener.stop()
        }
    }

    @Test
    fun whenNoAddressAnswersThePersonIsToldWhatToCheck() = runBlocking {
        val closedPort = java.net.ServerSocket(0).use { it.localPort }
        val code = PairingCode("127.0.0.1", closedPort, PairingCode.newSecret(), ByteArray(32), "Desk")
        val e = assertFailsWith<LinkException> { LinkDialer.pairAt(code, newKey("phone"), "Test phone", { emptyList() }) }
        assertTrue(e.message!!.contains("same Wi-Fi"), e.message)
        val two = PairingCode("127.0.0.1", closedPort, PairingCode.newSecret(), ByteArray(32), "Desk", listOf("localhost"))
        val e2 = assertFailsWith<LinkException> { LinkDialer.pairAt(two, newKey("phone2"), "Test phone", { emptyList() }) }
        assertTrue(e2.message!!.contains("127.0.0.1, localhost"), e2.message)
    }

    @Test
    fun aLinkedPhoneSendsItsAiSetupAndTheKeyNeverShowsInText() = runBlocking {
        val got = CompletableDeferred<LinkSetup>()
        val pc = computer(listOf(echo)) { _, setup -> got.complete(setup); "Set up from Test phone: DeepSeek, deepseek-chat." }
        try {
            val phoneKs = newKey("phone")
            LinkDialer.pair(pc.listener.openPairing("127.0.0.1"), phoneKs, "Test phone", { emptyList() }).close()
            val linked = LinkDialer.connect("127.0.0.1", pc.listener.port, LinkedDevice("Test computer", pc.fingerprint), phoneKs, "Test phone", { emptyList() })
            val chosen = SetupProvider("deepseek", "DeepSeek", "OpenAiChat", "https://api.deepseek.com/v1", "deepseek", "deepseek-chat", "sk-secret-123")
            val setup = LinkSetup(chosen = chosen, others = listOf(chosen.copy(id = "openai", name = "OpenAI", baseUrl = "https://api.openai.com/v1", key = "sk-other")))
            assertEquals("Set up from Test phone: DeepSeek, deepseek-chat.", linked.sendSetup(setup))
            assertEquals(setup, withTimeout(5_000) { got.await() })
            assertFalse(setup.toString().contains("sk-"), setup.toString())
            linked.close()
        } finally {
            pc.listener.stop()
        }
    }

    @Test
    fun theComputerCanAskThePhoneForItsSetupAndAnOlderPhoneSaysItCannot() = runBlocking {
        val pc = computer(listOf(echo))
        try {
            val phoneKs = newKey("phone")
            LinkDialer.pair(pc.listener.openPairing("127.0.0.1"), phoneKs, "Test phone", { emptyList() }).close()
            var asked = 0
            val linked = LinkDialer.connect(
                "127.0.0.1", pc.listener.port, LinkedDevice("Test computer", pc.fingerprint), phoneKs, "Test phone", { emptyList() },
                onSetupAsk = { asked++; "Asking on the phone." },
            )
            val toPhone = withTimeout(5_000) { while (pc.peers.size < 2) kotlinx.coroutines.delay(20); pc.peers.last() }
            assertTrue(toPhone.askSetup())
            assertEquals(1, asked)
            linked.close()

            // A phone from before atom/setup/ask: not an error, just false.
            val older = LinkDialer.connect("127.0.0.1", pc.listener.port, LinkedDevice("Test computer", pc.fingerprint), phoneKs, "Test phone", { emptyList() })
            val toOlder = withTimeout(5_000) { while (pc.peers.size < 3) kotlinx.coroutines.delay(20); pc.peers.last() }
            assertFalse(toOlder.askSetup())
            older.close()
        } finally {
            pc.listener.stop()
        }
    }

    @Test
    fun aSetupOutsideTheLimitsIsRefused() {
        val ok = SetupProvider("x", "X", "OpenAiChat", "https://x.example/v1", "x", "m", "k")
        assertEquals(LinkSetup(chosen = ok), LinkSetup.fromJson(LinkSetup(chosen = ok).toJson()))
        assertFailsWith<LinkException> { LinkSetup.fromJson(LinkSetup(chosen = ok.copy(baseUrl = "file:///etc/passwd")).toJson()) }
        assertFailsWith<LinkException> { LinkSetup.fromJson(LinkSetup(chosen = ok.copy(key = "a\nb")).toJson()) }
        assertFailsWith<LinkException> { LinkSetup.fromJson(LinkSetup(v = 2, chosen = ok).toJson()) }
        assertFailsWith<LinkException> { LinkSetup.fromJson(LinkSetup(others = List(LinkSetup.MAX_OTHERS + 1) { ok }).toJson()) }
    }

    @Test
    fun phonePairsThenEachSideUsesTheOthersTools() = runBlocking {
        val pc = computer(listOf(echo))
        try {
            val phoneKs = newKey("phone")
            val code = pc.listener.openPairing("127.0.0.1")
            val phoneTool = FakeTool("notifications") { _, _ -> ToolResult.ok("2 new texts") }
            val phone = LinkDialer.pair(PairingCode.parse(code.encode())!!, phoneKs, "Test phone", { listOf(phoneTool) })
            assertEquals("Test computer", phone.peerName)
            assertEquals(1, pc.known.size)
            assertTrue(Fingerprints.same(fingerprint(phoneKs), pc.known.single().fingerprint))
            assertEquals("Test phone", pc.known.single().name)

            val remote = phone.remoteTools("pc_")
            assertEquals(listOf("pc_echo"), remote.map { it.spec.name })
            assertEquals(Risk.Read, remote.single().risk)
            val r = remote.single().run(buildJsonObject { put("text", "hi") }, Ctx(true))
            assertEquals("echo: hi", r.text)
            assertFalse(r.isError)

            // The computer calls the phone's tool over the same link.
            val fromPc = withTimeout(5_000) { while (pc.peers.isEmpty()) delay(20); pc.peers.single() }
            val onPhone = fromPc.remoteTools("phone_").single()
            assertEquals("2 new texts", onPhone.run(JsonObject(emptyMap()), Ctx(true)).text)
            phone.close()
        } finally {
            pc.listener.stop()
        }
    }

    @Test
    fun aLinkedPhoneReconnectsWithoutACodeAndAnUnknownOneIsRefused() = runBlocking {
        val pc = computer(listOf(echo))
        try {
            val phoneKs = newKey("phone")
            val code = pc.listener.openPairing("127.0.0.1")
            LinkDialer.pair(code, phoneKs, "Test phone", { emptyList() }).close()
            val computerDevice = LinkedDevice("Test computer", pc.fingerprint)

            val again = LinkDialer.connect("127.0.0.1", pc.listener.port, computerDevice, phoneKs, "Test phone", { emptyList() })
            assertEquals("echo: ok", again.remoteTools("pc_").single().run(buildJsonObject { put("text", "ok") }, Ctx(true)).text)
            again.close()
            withTimeout(5_000) { while (pc.kinds.size < 2) delay(20) }
            assertEquals(listOf(true, false), pc.kinds.toList())
            withTimeout(5_000) { pc.peers.last().awaitClose() }

            // Another phone, with no code showing: refused during the handshake or right after it.
            val stranger = newKey("stranger")
            val refused = runCatching {
                LinkDialer.connect("127.0.0.1", pc.listener.port, computerDevice, stranger, "Stranger", { emptyList() })
            }
            assertTrue(refused.isFailure)
            assertEquals(1, pc.known.size)
        } finally {
            pc.listener.stop()
        }
    }

    @Test
    fun aWrongSecretIsRefusedAndNothingIsSaved() = runBlocking {
        val pc = computer(listOf(echo))
        try {
            val code = pc.listener.openPairing("127.0.0.1")
            val wrong = code.copy(secret = PairingCode.newSecret())
            assertFailsWith<LinkException> { LinkDialer.pair(wrong, newKey("phone"), "Test phone", { emptyList() }) }
            assertTrue(pc.known.isEmpty())
        } finally {
            pc.listener.stop()
        }
    }

    @Test
    fun thePhoneRefusesAComputerWhoseKeyIsNotTheOneInTheCode() = runBlocking {
        val pc = computer(listOf(echo))
        try {
            val code = pc.listener.openPairing("127.0.0.1")
            val forged = code.copy(fingerprint = fingerprint(newKey("impostor")))
            assertFailsWith<LinkException> { LinkDialer.pair(forged, newKey("phone"), "Test phone", { emptyList() }) }
            assertTrue(pc.known.isEmpty())
        } finally {
            pc.listener.stop()
        }
    }

    @Test
    fun theActingDeviceAsksOnTheCallersScreenBeforeARiskyCall() = runBlocking {
        val ran = CopyOnWriteArrayList<String>()
        val guarded = FakeTool("delete_file", Risk.Sensitive) { _, _ ->
            ran += "delete"
            ToolResult.ok("deleted")
        }
        val pc = computer(listOf(guarded))
        try {
            val phone = LinkDialer.pair(pc.listener.openPairing("127.0.0.1"), newKey("phone"), "Test phone", { emptyList() })
            val tool = phone.remoteTools("pc_").single()
            assertEquals(Risk.Sensitive, tool.risk)
            // The computer asks, so the phone's own runtime must not ask a second time.
            assertEquals(Risk.Act, tool.riskFor(JsonObject(emptyMap())))
            val no = Ctx(false)
            val r = tool.run(JsonObject(emptyMap()), no)
            assertTrue(r.isError)
            assertEquals(1, no.asked.size)
            assertTrue(no.asked.single().startsWith("On Test computer: delete_file"), no.asked.single())
            assertTrue(ran.isEmpty())
            val yes = Ctx(true)
            assertEquals("deleted", tool.run(JsonObject(emptyMap()), yes).text)
            assertEquals(1, yes.asked.size)
            assertEquals(listOf("delete"), ran)
            phone.close()
        } finally {
            pc.listener.stop()
        }
    }

    @Test
    fun aToolsOwnQuestionAlsoGoesToTheCaller() = runBlocking {
        val asked = CompletableDeferred<Boolean>()
        val askingTool = FakeTool("open_file", Risk.Act) { _, ctx ->
            val ok = ctx.confirm("Open report.txt?")
            asked.complete(ok)
            if (ok) ToolResult.ok("opened") else ToolResult.error("The user said no.")
        }
        val pc = computer(listOf(askingTool))
        try {
            val phone = LinkDialer.pair(pc.listener.openPairing("127.0.0.1"), newKey("phone"), "Test phone", { emptyList() })
            val no = Ctx(false)
            assertTrue(phone.remoteTools("pc_").single().run(JsonObject(emptyMap()), no).isError)
            assertEquals(listOf("Open report.txt?"), no.asked)
            assertFalse(asked.await())
            phone.close()
        } finally {
            pc.listener.stop()
        }
    }

    // ---- the computer dials the phone (DialBack) ----------------------------------------------------------------

    private val loopback: InetAddress = InetAddress.getLoopbackAddress()

    private fun closedPort(): Int = java.net.ServerSocket(0).use { it.localPort }

    @Test
    fun whenThePhoneCannotReachTheComputerTheComputerDialsThePhoneAndTheyPair() = runBlocking {
        val pc = computer(listOf(echo))
        val phoneKs = newKey("phone")
        val back = DialBackListener(phoneKs).start(0, loopback)
        try {
            // Nothing answers where the code says the computer is, as behind the Mac's firewall.
            val code = pc.listener.openPairing("127.0.0.1").copy(port = closedPort())
            val waiting = CompletableDeferred<Unit>()
            val phoneTool = FakeTool("notifications") { _, _ -> ToolResult.ok("2 new texts") }
            val pairing = async(Dispatchers.IO) {
                LinkDialer.pairAt(code, phoneKs, "Test phone", { listOf(phoneTool) }, back = back, onWaiting = { waiting.complete(Unit) })
            }
            // The phone tried and could not get in; it says so only as "waiting", not as a failure.
            withTimeout(15_000) { waiting.await() }
            assertFalse(pairing.isCompleted)
            assertTrue(pc.listener.dial("127.0.0.1", back.port))
            val paired = withTimeout(15_000) { pairing.await() }
            assertTrue(paired.dialledBack)
            assertTrue(pc.listener.pairedByDialling)
            assertEquals("Test computer", paired.peer.peerName)
            assertEquals(1, pc.known.size)
            assertEquals("Test phone", pc.known.single().name)
            assertTrue(Fingerprints.same(fingerprint(phoneKs), pc.known.single().fingerprint))

            // The same link as the other way: each side uses the other's tools.
            val remote = paired.peer.remoteTools("pc_").single()
            assertEquals("echo: hi", remote.run(buildJsonObject { put("text", "hi") }, Ctx(true)).text)
            val fromPc = pc.peers.single()
            assertTrue(fromPc.outgoing)
            assertEquals(listOf(true), pc.kinds.toList())
            assertEquals("2 new texts", fromPc.remoteTools("phone_").single().run(JsonObject(emptyMap()), Ctx(true)).text)
            paired.peer.close()
        } finally {
            back.stop()
            pc.listener.stop()
        }
    }

    @Test
    fun aLinkedComputerDialsThePhoneAgainWithoutACodeAndAStrangerIsRefused() = runBlocking {
        val pc = computer(listOf(echo))
        val phoneKs = newKey("phone")
        val got = CompletableDeferred<LinkPeer>()
        val calls = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + Dispatchers.IO)
        val back = DialBackListener(phoneKs, linked = { listOf(pc.fingerprint) }, onLinked = { socket, _ ->
            calls.launch { runCatching { LinkDialer.accepted(socket, "Test phone", { emptyList() }) }.onSuccess { got.complete(it) } }
        }).start(0, loopback)
        val stranger = computer(listOf(echo), keyName = "stranger-computer")
        try {
            LinkDialer.pair(pc.listener.openPairing("127.0.0.1"), phoneKs, "Test phone", { emptyList() }).close()
            assertEquals(1, pc.known.size)
            // No code is showing now: the computer dials the linked phone, and it is a linked link, not a pairing one.
            assertTrue(pc.listener.dial("127.0.0.1", back.port))
            val phone = withTimeout(10_000) { got.await() }
            assertEquals("Test computer", phone.peerName)
            assertEquals("echo: ok", phone.remoteTools("pc_").single().run(buildJsonObject { put("text", "ok") }, Ctx(true)).text)
            withTimeout(5_000) { while (pc.kinds.size < 2) delay(20) }
            assertEquals(listOf(true, false), pc.kinds.toList())
            phone.close()

            // A computer the phone is not linked with gets no further than TLS, even with a code of its own showing.
            stranger.listener.openPairing("127.0.0.1")
            stranger.listener.dial("127.0.0.1", back.port)
            delay(500)
            assertTrue(stranger.known.isEmpty())
            assertEquals(0, stranger.peers.count { !it.closed })
        } finally {
            back.stop()
            calls.cancel()
            stranger.listener.stop()
            pc.listener.stop()
        }
    }

    @Test
    fun withoutTheCodesSecretNoDeviceGetsInEitherWay() = runBlocking {
        val pc = computer(listOf(echo))
        val stranger = computer(listOf(echo), keyName = "stranger-computer")
        val phoneKs = newKey("phone")
        val back = DialBackListener(phoneKs).start(0, loopback)
        val fakeKs = newKey("fake-phone")
        val fakeBack = DialBackListener(fakeKs).start(0, loopback)
        try {
            val code = pc.listener.openPairing("127.0.0.1").copy(port = closedPort())

            // A device that never saw the code waits to be dialled, posing as the phone. The computer's key is no
            // secret (it is in the code and on the network), so TLS lets it through, but it cannot prove the code.
            val fakeWaiting = CompletableDeferred<Unit>()
            val guessed = code.copy(secret = PairingCode.newSecret())
            val fake = async(Dispatchers.IO) {
                runCatching { LinkDialer.pairAt(guessed, fakeKs, "Fake", { emptyList() }, back = fakeBack, onWaiting = { fakeWaiting.complete(Unit) }, backWaitMs = 8_000) }
            }
            withTimeout(15_000) { fakeWaiting.await() }
            pc.listener.dial("127.0.0.1", fakeBack.port)
            val faked = withTimeout(20_000) { fake.await() }
            assertTrue(faked.isFailure)
            assertTrue(pc.known.isEmpty())
            assertFalse(pc.listener.pairedByDialling)

            // The real phone waits for the computer in its code: another computer's call is refused in TLS.
            val waiting = CompletableDeferred<Unit>()
            val real = async(Dispatchers.IO) {
                runCatching { LinkDialer.pairAt(code, phoneKs, "Test phone", { emptyList() }, back = back, onWaiting = { waiting.complete(Unit) }, backWaitMs = 6_000) }
            }
            withTimeout(15_000) { waiting.await() }
            stranger.listener.openPairing("127.0.0.1")
            stranger.listener.dial("127.0.0.1", back.port)
            val result = withTimeout(20_000) { real.await() }
            assertTrue(result.isFailure)
            // Neither way worked, so the person gets the usual advice.
            assertTrue(result.exceptionOrNull()!!.message!!.startsWith(LinkDialer.UNREACHABLE), result.exceptionOrNull()!!.message)
            assertTrue(stranger.known.isEmpty())
            assertTrue(pc.known.isEmpty())
        } finally {
            back.stop()
            fakeBack.stop()
            stranger.listener.stop()
            pc.listener.stop()
        }
    }

    @Test
    fun withTheComputerReachableThePhoneStillDialsItAsBefore() = runBlocking {
        val pc = computer(listOf(echo))
        val phoneKs = newKey("phone")
        val back = DialBackListener(phoneKs).start(0, loopback)
        try {
            val started = System.currentTimeMillis()
            val paired = LinkDialer.pairAt(pc.listener.openPairing("127.0.0.1"), phoneKs, "Test phone", { emptyList() }, back = back)
            assertFalse(paired.dialledBack)
            assertEquals("127.0.0.1", paired.host)
            assertTrue(System.currentTimeMillis() - started < LinkDialer.CONNECT_TIMEOUT_MS, "waited for the computer's call")
            assertFalse(pc.listener.pairedByDialling)
            assertEquals(1, pc.known.size)
            assertEquals(listOf(true), pc.kinds.toList())
            assertFalse(pc.peers.single().outgoing)
            paired.peer.close()
        } finally {
            back.stop()
            pc.listener.stop()
        }
    }

    @Test
    fun aPairingPhonesNameOnTheNetworkComesFromTheCodeAndSaysNothingElse() {
        val secret = PairingCode.newSecret()
        val name = DialBack.instanceName(secret)
        assertEquals(name, DialBack.instanceName(secret.copyOf()))
        assertFalse(name == DialBack.instanceName(PairingCode.newSecret()))
        assertTrue(name.startsWith("atom-pair-") && name.length <= 63, name)
        assertFalse(name.contains(Fingerprints.hex(secret).take(8)))
    }

    @Test
    fun aResultWithoutItsPrivacyMarkCountsAsSensitive() {
        val r = LinkPeer.resultFrom(buildJsonObject {
            put("content", kotlinx.serialization.json.buildJsonArray { add(buildJsonObject { put("type", "text"); put("text", "a") }) })
        })
        assertEquals("a", r.text)
        assertTrue(r.sensitive)
        assertNotNull(r)
    }
}
