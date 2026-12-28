package atom.linked

import atom.core.io.deleteTreeNoFollow
import atom.core.llm.ToolSpec
import atom.core.tool.Risk
import atom.core.tool.Tool
import atom.core.tool.ToolContext
import atom.core.tool.ToolResult
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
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
import java.security.cert.X509Certificate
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
    private fun keyStore(name: String): KeyStore {
        val f = File(dir, "$name.p12")
        val keytool = File(System.getProperty("java.home"), "bin/keytool").path
        val p = ProcessBuilder(
            keytool, "-genkeypair", "-alias", "atom", "-keyalg", "EC", "-groupname", "secp256r1", "-sigalg", "SHA256withECDSA",
            "-dname", "CN=$name", "-validity", "3650", "-storetype", "PKCS12", "-keystore", f.path,
            "-storepass", String(pass), "-keypass", String(pass),
        ).redirectErrorStream(true).start()
        val out = p.inputStream.bufferedReader().readText()
        assertEquals(0, p.waitFor(), out)
        return KeyStore.getInstance("PKCS12").apply { f.inputStream().use { load(it, pass) } }
    }

    private fun fingerprint(ks: KeyStore): ByteArray = Fingerprints.of(ks.getCertificate("atom") as X509Certificate)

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
    )

    private fun computer(tools: List<Tool>): Computer {
        val ks = keyStore("computer")
        val known = CopyOnWriteArrayList<LinkedDevice>()
        val peers = CopyOnWriteArrayList<LinkPeer>()
        val listener = LinkListener(
            ks, pass, "Test computer", { known }, { tools },
            onPeer = { peer, _ -> peers += peer },
            onPaired = { known += it },
        ).start(InetAddress.getLoopbackAddress())
        return Computer(listener, known, peers, fingerprint(ks))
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
    fun phonePairsThenEachSideUsesTheOthersTools() = runBlocking {
        val pc = computer(listOf(echo))
        try {
            val phoneKs = keyStore("phone")
            val code = pc.listener.openPairing("127.0.0.1", pc.fingerprint)
            val phoneTool = FakeTool("notifications") { _, _ -> ToolResult.ok("2 new texts") }
            val phone = LinkDialer.pair(PairingCode.parse(code.encode())!!, phoneKs, pass, "Test phone", { listOf(phoneTool) })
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
            val phoneKs = keyStore("phone")
            val code = pc.listener.openPairing("127.0.0.1", pc.fingerprint)
            LinkDialer.pair(code, phoneKs, pass, "Test phone", { emptyList() }).close()
            val computerDevice = LinkedDevice("Test computer", pc.fingerprint)

            val again = LinkDialer.connect("127.0.0.1", pc.listener.port, computerDevice, phoneKs, pass, "Test phone", { emptyList() })
            assertEquals("echo: ok", again.remoteTools("pc_").single().run(buildJsonObject { put("text", "ok") }, Ctx(true)).text)
            again.close()

            // Another phone, with no code showing: refused during the handshake or right after it.
            val stranger = keyStore("stranger")
            val refused = runCatching {
                LinkDialer.connect("127.0.0.1", pc.listener.port, computerDevice, stranger, pass, "Stranger", { emptyList() })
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
            val code = pc.listener.openPairing("127.0.0.1", pc.fingerprint)
            val wrong = code.copy(secret = PairingCode.newSecret())
            assertFailsWith<LinkException> { LinkDialer.pair(wrong, keyStore("phone"), pass, "Test phone", { emptyList() }) }
            assertTrue(pc.known.isEmpty())
        } finally {
            pc.listener.stop()
        }
    }

    @Test
    fun thePhoneRefusesAComputerWhoseKeyIsNotTheOneInTheCode() = runBlocking {
        val pc = computer(listOf(echo))
        try {
            val code = pc.listener.openPairing("127.0.0.1", pc.fingerprint)
            val forged = code.copy(fingerprint = fingerprint(keyStore("impostor")))
            assertFailsWith<LinkException> { LinkDialer.pair(forged, keyStore("phone"), pass, "Test phone", { emptyList() }) }
            assertTrue(pc.known.isEmpty())
        } finally {
            pc.listener.stop()
        }
    }

    @Test
    fun aToolsQuestionGoesToTheDeviceThatCalledIt() = runBlocking {
        val asked = CompletableDeferred<Boolean>()
        val guarded = FakeTool("delete_file", Risk.Sensitive) { _, ctx ->
            val ok = ctx.confirm("Delete report.txt on Test computer?")
            asked.complete(ok)
            if (ok) ToolResult.ok("deleted") else ToolResult.error("The user said no.")
        }
        val pc = computer(listOf(guarded))
        try {
            val phone = LinkDialer.pair(pc.listener.openPairing("127.0.0.1", pc.fingerprint), keyStore("phone"), pass, "Test phone", { emptyList() })
            val tool = phone.remoteTools("pc_").single()
            assertEquals(Risk.Sensitive, tool.risk)
            val no = Ctx(false)
            val r = tool.run(JsonObject(emptyMap()), no)
            assertTrue(r.isError)
            assertEquals(listOf("Delete report.txt on Test computer?"), no.asked)
            assertFalse(asked.await())
            val yes = Ctx(true)
            assertEquals("deleted", tool.run(JsonObject(emptyMap()), yes).text)
            phone.close()
        } finally {
            pc.listener.stop()
        }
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
