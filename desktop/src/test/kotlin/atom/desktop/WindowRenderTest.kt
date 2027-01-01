package atom.desktop

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import atom.core.io.deleteTreeNoFollow
import atom.core.llm.ToolSpec
import atom.core.tool.Risk
import atom.core.tool.Tool
import atom.core.tool.ToolContext
import atom.core.tool.ToolResult
import atom.linked.LinkDialer
import atom.linked.LinkPeer
import atom.linked.LinkedDevice
import atom.linked.PairingCode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.jetbrains.skia.EncodedImageFormat
import java.io.File
import java.nio.file.Files
import java.util.Base64
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * Draws the window off-screen in its main states (first run, pairing with and without a firewall problem, choosing
 * an AI, a chat with a question, the phone and AI places, and a small window), each light and dark, and prints each
 * picture (PNG, base64) to the test output, so a build log shows what the window looks like without a screen.
 *
 * Off-screen there is no system glass, so the window is drawn opaque, as on Linux. The glass pictures put a blurred
 * picture where the Mac's desktop would show through, to see the see-through side bar and the title bar strip.
 */
class WindowRenderTest {
    private val dir: File = Files.createTempDirectory("atom-render-test").toFile()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val hubs = mutableListOf<Hub>()
    private val links = mutableListOf<LinkPeer>()

    @AfterTest
    fun cleanUp() {
        links.forEach { runCatching { it.close() } }
        hubs.forEach { it.stop() }
        scope.cancel()
        dir.deleteTreeNoFollow()
    }

    private val status = object : Tool {
        override val spec = ToolSpec("device_status", "Battery and more", buildJsonObject { put("type", "object") })
        override val risk = Risk.Read
        override suspend fun run(args: JsonObject, ctx: ToolContext) = ToolResult("battery: 64%")
    }

    /** A Mac whose firewall is on and does not list ATOM yet, or one with the firewall off. */
    private fun mac(firewallOn: Boolean) = NetChecker(
        os = "Mac OS X",
        appPath = "/Applications/ATOM.app",
        run = { argv ->
            val cmd = argv.joinToString(" ")
            when {
                "--getglobalstate" in cmd -> 0 to if (firewallOn) "Firewall is enabled. (State = 1)" else "Firewall is disabled. (State = 0)"
                "--getblockall" in cmd -> 0 to "Firewall has block all state set to disabled."
                "--getappblocked" in cmd -> 0 to "The application is not part of the firewall"
                else -> null
            }
        },
        nics = { listOf(Nic("en0", listOf("192.168.1.41"))) },
        addresses = { listOf("192.168.1.41") },
    )

    private fun model(
        name: String,
        firewallOn: Boolean = false,
        makeChat: ((DesktopAi, suspend () -> List<Tool>, String) -> WindowModel.Chat)? = null,
        prepare: (File, PhoneBook) -> Unit = { _, _ -> },
    ): Pair<WindowModel, Hub> {
        val home = File(dir, name).also { it.mkdirs() }
        val book = PhoneBook(File(home, "phones.json"))
        prepare(home, book)
        val hub = Hub(DesktopKey.load(home), book, "Studio Mac", 0).also { hubs += it }
        val sharing = SharingStore(File(home, "sharing.json")).also { it.set(Sharing(files = true, open = true)) }
        val model = if (makeChat != null) {
            WindowModel(home, book, hub, scope, sharing, netChecker = mac(firewallOn), makeChat = makeChat)
        } else {
            WindowModel(home, book, hub, scope, sharing, netChecker = mac(firewallOn))
        }
        return model to hub
    }

    private fun waitFor(what: String, cond: () -> Boolean) {
        val end = System.currentTimeMillis() + 15_000
        while (!cond()) {
            check(System.currentTimeMillis() < end) { "timed out waiting for $what" }
            Thread.sleep(50)
        }
    }

    /** Pairs a phone called Pixel 8 with [model] over this computer's own network and keeps it connected. */
    private fun connectPhone(model: WindowModel, hub: Hub) = runBlocking {
        model.startPairing("127.0.0.1")
        val code = PairingCode.parse(model.state.value.pairingCode!!)!!
        val phoneKey = DesktopKey.load(File(dir, "phone-${hub.port}"))
        LinkDialer.pair(code, phoneKey, "Pixel 8", { listOf(status) }).close()
        waitFor("the phone to pair") { model.state.value.phones.isNotEmpty() && model.state.value.pairingCode == null }
        links += LinkDialer.connect("127.0.0.1", hub.port, LinkedDevice("Studio Mac", hub.fingerprint), phoneKey, "Pixel 8", { listOf(status) })
        waitFor("the phone to connect") { model.state.value.connected.isNotEmpty() }
    }

    private fun linkedPhone(book: PhoneBook) = book.add(LinkedDevice("Pixel 8", ByteArray(32) { it.toByte() }))

    private val scripted: (DesktopAi, suspend () -> List<Tool>, String) -> WindowModel.Chat = { _, _, _ ->
        WindowModel.Chat { _, ctx, onStep ->
            onStep("Opened Settings on Pixel 8")
            onStep("Found Do Not Disturb")
            ctx.confirm("Turn on Do Not Disturb on Pixel 8 until 6 pm")
            "Done."
        }
    }

    private fun chatHistory(home: File) {
        DesktopAi.save(home, DesktopAi("openai", "gpt-4.1", "sk-test"))
        ChatLog.save(
            home,
            listOf(
                ChatLog.Entry("Note", "Now using OpenAI, gpt-4.1."),
                ChatLog.Entry("You", "How much battery does my phone have?"),
                ChatLog.Entry("Step", "Checked the battery on Pixel 8"),
                ChatLog.Entry("Atom", "Your Pixel 8 is at 64% and charging. It should be full in about 40 minutes, so you can leave it on the charger while you work."),
            ),
        )
    }

    @Test
    fun theWindowDraws() {
        // First run: no phone, no AI, before a code is shown.
        val (fresh, _) = model("fresh")
        shot("empty", fresh)

        // The code, with a network that looks fine.
        val (pairing, _) = model("pairing")
        pairing.startPairing("192.168.1.41")
        waitFor("the network check") { pairing.state.value.netCheck != null }
        shot("pairing", pairing)

        // The code, with the Mac's firewall in the way and its one-click fix.
        val (firewall, _) = model("firewall", firewallOn = true)
        firewall.startPairing("192.168.1.41")
        waitFor("the network check") { firewall.state.value.netCheck?.problems?.isNotEmpty() == true }
        shot("pairing-firewall", firewall)
        shot("small-pairing", firewall, 800, 560)

        // Step two: a phone is linked, no AI yet.
        val (setupAi, _) = model("setup-ai") { _, book -> linkedPhone(book) }
        shot("setup-ai", setupAi)

        // The chat, empty, with the examples.
        val (empty, _) = model("chat-empty") { home, book ->
            linkedPhone(book)
            DesktopAi.save(home, DesktopAi("openai", "gpt-4.1", "sk-test"))
        }
        empty.finishSetup()
        shot("chat-empty", empty)
        shot("ai-dialog", empty, start = Pane.Ai, aiDialog = true)

        // A linked and connected phone, a chat with steps, ATOM working and asking before a risky step.
        val (chat, chatHub) = model("chat", makeChat = scripted) { home, _ -> chatHistory(home) }
        connectPhone(chat, chatHub)
        shot("phone", chat, start = Pane.Phone)
        shot("ai", chat, start = Pane.Ai)
        chat.send("Turn on Do Not Disturb until 6 pm")
        waitFor("the question") { chat.state.value.question != null }
        shot("chat", chat)
        shot("small-chat", chat, 800, 560)

        // Linking another phone from the phone place, in a small window, with the firewall in the way.
        val (more, _) = model("more", firewallOn = true) { _, book -> linkedPhone(book) }
        more.finishSetup()
        more.startPairing("192.168.1.41")
        waitFor("the network check") { more.state.value.netCheck?.problems?.isNotEmpty() == true }
        shot("small-phone", more, 800, 560, Pane.Phone)

        // As on a Mac with the system's glass behind the side bar and the traffic lights in the title bar strip.
        shot("glass-chat", chat, glass = true)
        shot("glass-phone", chat, start = Pane.Phone, glass = true)
    }

    private fun shot(
        name: String,
        model: WindowModel,
        width: Int = 1040,
        height: Int = 720,
        start: Pane = Pane.Chat,
        aiDialog: Boolean = false,
        glass: Boolean = false,
    ) {
        for (dark in listOf(false, true)) {
            val scene = ImageComposeScene(width, height) {
                if (glass) {
                    Desktop(dark) {
                        AtomWindow(
                            model, start = start, autoPair = false, aiDialog = aiDialog, dark = dark,
                            backdrop = Backdrop.Vibrancy, chrome = Chrome(top = 28.dp, strip = { TrafficLights() }),
                        )
                    }
                } else {
                    AtomWindow(model, start = start, autoPair = false, aiDialog = aiDialog, dark = dark)
                }
            }
            val tag = "$name-" + if (dark) "dark" else "light"
            try {
                var t = 0L
                repeat(12) {
                    scene.render(t)
                    Thread.sleep(40)
                    t += 150_000_000L
                }
                val png = scene.render(t).encodeToData(EncodedImageFormat.PNG)?.bytes
                assertTrue(png != null && png.size > 1000, "the $tag window drew nothing")
                println("WINDOW_SHOT $tag ${Base64.getEncoder().encodeToString(png)}")
            } finally {
                scene.close()
            }
        }
    }
}

/** A stand-in for what the Mac's glass shows: a colourful desktop picture, blurred and tinted as the system does. */
@Composable
private fun Desktop(dark: Boolean, content: @Composable () -> Unit) {
    Box(Modifier.fillMaxSize()) {
        Canvas(Modifier.fillMaxSize().blur(60.dp)) {
            drawRect(Brush.linearGradient(listOf(Color(0xFF1D4ED8), Color(0xFF7C3AED), Color(0xFFDB2777), Color(0xFFF59E0B))))
            drawCircle(Color(0xFF22D3EE), radius = size.minDimension * 0.35f, center = Offset(size.width * 0.12f, size.height * 0.75f))
            drawCircle(Color(0xFFFDE047), radius = size.minDimension * 0.22f, center = Offset(size.width * 0.2f, size.height * 0.2f))
        }
        // The system's material lays its own light or dark tint over the picture.
        Box(Modifier.fillMaxSize().background(if (dark) Color(0xB31E1E1E) else Color(0xB3F2F2F2)))
        content()
    }
}

@Composable
private fun TrafficLights() {
    Row(Modifier.fillMaxSize().padding(start = 14.dp), verticalAlignment = Alignment.CenterVertically) {
        listOf(Color(0xFFFF5F57), Color(0xFFFEBC2E), Color(0xFF28C840)).forEach {
            Box(Modifier.padding(end = 8.dp).size(12.dp).clip(CircleShape).background(it))
        }
    }
}
