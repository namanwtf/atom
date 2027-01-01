package atom.desktop

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.window.WindowDraggableArea
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.awt.ComposeWindow
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.painter.BitmapPainter
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.FrameWindowScope
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.WindowPlacement
import androidx.compose.ui.window.WindowState
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import atom.core.io.deleteTreeNoFollow
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextField
import top.yukonga.miuix.kmp.preference.WindowDropdownPreference
import top.yukonga.miuix.kmp.window.WindowDialog
import java.io.File

/** The ATOM coin, for the window and the task bar. */
internal fun appIcon(): Painter? = runCatching {
    val bytes = object {}.javaClass.getResourceAsStream("/atom-icon.png")!!.use { it.readBytes() }
    BitmapPainter(org.jetbrains.skia.Image.makeFromEncoded(bytes).toComposeImageBitmap())
}.getOrNull()

/**
 * Draws the window off-screen and opens the link port on a free port, then closes both: proof that this copy (and
 * the Java it runs on) has everything the window and the link need. Throws when something is missing.
 */
fun selfTest() {
    val dir = java.nio.file.Files.createTempDirectory("atom-selftest").toFile()
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    try {
        check(appIcon() != null) { "the app icon did not load" }
        val book = PhoneBook(File(dir, "phones.json"))
        val hub = Hub(DesktopKey.load(dir), book, "Self-test", 0)
        try {
            val model = WindowModel(dir, book, hub, scope, SharingStore(File(dir, "sharing.json")))
            model.startPairing("127.0.0.1")
            // Light and dark, as the window follows the system; then every place in the side bar, and offline AI.
            for (dark in listOf(false, true)) {
                val scene = androidx.compose.ui.ImageComposeScene(800, 560) { AtomWindow(model, dark = dark) }
                try {
                    val png = scene.render().encodeToData(org.jetbrains.skia.EncodedImageFormat.PNG)?.bytes
                    check(png != null && png.size > 1000) { "the window drew nothing" }
                } finally {
                    scene.close()
                }
            }
            model.finishSetup()
            for (pane in Pane.entries) {
                val scene = androidx.compose.ui.ImageComposeScene(800, 560) { AtomWindow(model, start = pane, autoPair = false, offlineDialog = pane == Pane.Ai) }
                try {
                    val png = scene.render().encodeToData(org.jetbrains.skia.EncodedImageFormat.PNG)?.bytes
                    check(png != null && png.size > 1000) { "the ${pane.name} page drew nothing" }
                } finally {
                    scene.close()
                }
            }
            // The see-through background only decides here (nothing opens): it must never throw.
            NativeGlass.plan()
            selfTestLink(dir, hub)
        } finally {
            hub.stop()
        }
        selfTestHttps()
    } finally {
        scope.cancel()
        dir.deleteTreeNoFollow()
    }
}

/**
 * A phone pairs with [hub] over this computer's own network and calls a tool across the link: the packaged Java must
 * carry what TLS 1.3 with pinned keys needs, or the package is not published.
 */
private fun selfTestLink(dir: File, hub: Hub) = kotlinx.coroutines.runBlocking {
    val echo = object : atom.core.tool.Tool {
        override val spec = atom.core.llm.ToolSpec("echo", "Says ok", kotlinx.serialization.json.buildJsonObject { put("type", kotlinx.serialization.json.JsonPrimitive("object")) })
        override val risk = atom.core.tool.Risk.Read
        override suspend fun run(args: kotlinx.serialization.json.JsonObject, ctx: atom.core.tool.ToolContext) = atom.core.tool.ToolResult("link ok")
    }
    val phoneKey = DesktopKey.load(File(dir, "phone"))
    val (code, paired) = hub.openPairing("127.0.0.1")
    atom.linked.LinkDialer.pair(code, phoneKey, "Self-test phone", { listOf(echo) }).close()
    kotlinx.coroutines.withTimeout(10_000) { paired.await() }
    val phone = atom.linked.LinkDialer.connect("127.0.0.1", hub.port, atom.linked.LinkedDevice("Self-test", hub.fingerprint), phoneKey, "Self-test phone", { listOf(echo) })
    try {
        val peer = checkNotNull(hub.phone(timeoutMs = 10_000)) { "the phone did not connect over the link" }.second
        val tool = peer.remoteTools("").firstOrNull { it.spec.name == "echo" } ?: error("the phone's tool did not come across the link")
        val ctx = object : atom.core.tool.ToolContext {
            override val taskId = "selftest"
            override suspend fun confirm(action: String) = false
        }
        val r = tool.run(kotlinx.serialization.json.JsonObject(emptyMap()), ctx)
        check(r.text == "link ok") { "a call across the link came back wrong: ${r.text}" }
    } finally {
        phone.close()
    }
}

/**
 * A secure web request, as the AI services get, with the packaged Java's own certificates and ciphers. The packaging
 * run is online; set ATOM_SELFTEST_OFFLINE to skip it elsewhere.
 */
private fun selfTestHttps() {
    if (System.getenv("ATOM_SELFTEST_OFFLINE") != null) return
    val c = java.net.URI("https://api.github.com/zen").toURL().openConnection() as javax.net.ssl.HttpsURLConnection
    c.connectTimeout = 15_000
    c.readTimeout = 15_000
    c.setRequestProperty("User-Agent", "atom-selftest")
    try {
        val code = c.responseCode
        check(code in 200..499) { "the secure web request failed with $code" }
        check(c.cipherSuite.isNotEmpty()) { "no cipher for the secure web request" }
    } finally {
        c.disconnect()
    }
}

/** Opens ATOM's window on this computer and returns when it is closed. */
fun runWindow(home: File, book: PhoneBook, hub: Hub, sharing: SharingStore? = null) {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    // The chat here is the user at this computer: it may use the computer's own files, terminal and screen, asking in the
    // window before anything risky, whatever the phone is allowed.
    val own = ComputerTools({ Sharing(files = true, changeFiles = true, open = true, terminal = true, screen = true) }, computerName = hub.name, local = true)
    val model = WindowModel(home, book, hub, scope, sharing, own::offered, startLive = atom.desktop.live.DesktopLive::startFromWindow)
    atom.desktop.live.DesktopLive.open(scope) { model.state.value.ai } // ATOM Live: the Live button, the shortcut, the phone
    try {
        openWindow(model)
    } finally {
        atom.desktop.live.DesktopLive.close()
        scope.cancel()
        hub.stop()
    }
}

/**
 * Opens the window for [model] with the system's glass where there is one. [probe], when given, is called once the
 * window is on screen, with the window and what is behind it now; it may close the app.
 */
internal fun openWindow(model: WindowModel, probe: (suspend (ComposeWindow, () -> Backdrop, () -> Unit) -> Unit)? = null) {
    // The Mac's menu bar shows the app's name, and the title bar follows the system's light or dark look.
    System.setProperty("apple.awt.application.appearance", "system")
    System.setProperty("apple.awt.application.name", "ATOM")
    val plan = NativeGlass.plan()
    // Windows: no white painted under the drawing surface, so its see-through pixels show the system's glass.
    if (plan == Backdrop.Mica) System.setProperty("sun.awt.noerasebackground", "true")
    val size = startSize()
    application {
        val state = rememberWindowState(size = size)
        val icon = remember { appIcon() }
        when (plan) {
            Backdrop.Vibrancy -> MacWindow(model, state, icon, ::exitApplication, probe)
            Backdrop.Mica -> WindowsWindow(model, state, icon, ::exitApplication, probe)
            Backdrop.Solid -> Window(onCloseRequest = ::exitApplication, title = TITLE, icon = icon, state = state) {
                LaunchedEffect(Unit) { window.minimumSize = java.awt.Dimension(800, 560) }
                if (probe != null) LaunchedEffect(window) { probe(window, { Backdrop.Solid }, ::exitApplication) }
                AtomWindow(model)
            }
        }
        // ATOM Live's bar, screen frame and guide marks: shown only while a Live session runs.
        atom.desktop.live.LiveWindows()
    }
}

/** 1040 by 720, or less on a small screen, never under the smallest size the window works at (800 by 560). */
private fun startSize(): DpSize = runCatching {
    val room = java.awt.GraphicsEnvironment.getLocalGraphicsEnvironment().maximumWindowBounds
    DpSize(minOf(1040, room.width - 32).coerceAtLeast(800).dp, minOf(720, room.height - 32).coerceAtLeast(560).dp)
}.getOrDefault(DpSize(1040.dp, 720.dp))

/**
 * Not in the usage text: opens the real window with a sample chat for a few seconds, prints what is behind it and a
 * picture of the screen where it is (WINDOW_SHOT, PNG in base64), and closes. Run on a real Mac or Windows computer to
 * check the system's glass, which the off-screen pictures cannot show.
 */
fun glassCheck(name: String = "glass-real") {
    val dir = java.nio.file.Files.createTempDirectory("atom-glass").toFile()
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    val book = PhoneBook(File(dir, "phones.json"))
    val hub = Hub(DesktopKey.load(dir), book, "Glass check", 0)
    try {
        book.add(atom.linked.LinkedDevice("Pixel 8", ByteArray(32) { it.toByte() }))
        DesktopAi.save(dir, DesktopAi("openai", "gpt-4.1", "sk-test"))
        ChatLog.save(
            dir,
            listOf(
                ChatLog.Entry("You", "How much battery does my phone have?"),
                ChatLog.Entry("Step", "Checked the battery on Pixel 8"),
                ChatLog.Entry("Atom", "Your Pixel 8 is at 64% and charging."),
            ),
        )
        val model = WindowModel(dir, book, hub, scope, SharingStore(File(dir, "sharing.json")))
        model.finishSetup()
        println("GLASS plan ${NativeGlass.plan()} on ${System.getProperty("os.name")} ${System.getProperty("os.version")} ${System.getProperty("os.arch")}")
        // Bright stripes behind the window, so the picture shows whether the side bar lets them through, blurred.
        val behind = runCatching {
            java.awt.Frame().apply {
                isUndecorated = true
                setBounds(0, 0, 1280, 900)
                add(object : java.awt.Canvas() {
                    override fun paint(g: java.awt.Graphics) {
                        val colors = listOf(java.awt.Color(0xE53935), java.awt.Color(0xFDD835), java.awt.Color(0x43A047), java.awt.Color(0x1E88E5))
                        for (i in 0 until 40) {
                            g.color = colors[i % colors.size]
                            g.fillRect(i * 48, 0, 48, height)
                        }
                    }
                })
                isVisible = true
            }
        }.getOrNull()
        openWindow(model) { window, backdrop, close ->
            kotlinx.coroutines.delay(5_000)
            println("GLASS backdrop ${backdrop()}")
            if (NativeGlass.mac) println("GLASS reduce transparency ${MacGlass.reducedTransparency()}")
            runCatching {
                val at = window.locationOnScreen
                val shot = java.awt.Robot().createScreenCapture(java.awt.Rectangle(at.x, at.y, window.width, window.height))
                val out = java.io.ByteArrayOutputStream()
                javax.imageio.ImageIO.write(shot, "png", out)
                println("WINDOW_SHOT $name ${java.util.Base64.getEncoder().encodeToString(out.toByteArray())}")
            }.onFailure { println("GLASS no picture: $it") }
            close()
        }
        behind?.dispose()
    } finally {
        scope.cancel()
        hub.stop()
        dir.deleteTreeNoFollow()
    }
}

private const val TITLE = "ATOM"

/**
 * A Mac: opened without the system frame and with a see-through drawing surface; [MacGlass] then gives it back its
 * title bar (see-through, with the traffic lights) and puts the system's blur behind it. Until that is confirmed the
 * window paints itself opaque, and if it fails ATOM draws its own close, minimise and zoom buttons and a strip to drag
 * the window by, so the window always works.
 */
@Composable
private fun MacWindow(
    model: WindowModel,
    state: WindowState,
    icon: Painter?,
    close: () -> Unit,
    probe: (suspend (ComposeWindow, () -> Backdrop, () -> Unit) -> Unit)?,
) {
    Window(onCloseRequest = close, title = TITLE, icon = icon, state = state, undecorated = true, transparent = true) {
        var backdrop by remember { mutableStateOf(Backdrop.Solid) }
        var failed by remember { mutableStateOf(false) }
        val dark = isSystemInDarkTheme()
        val darkNow by rememberUpdatedState(dark)
        DisposableEffect(window, dark) {
            val w = window
            w.minimumSize = java.awt.Dimension(800, 560)
            val restyle = {
                MacGlass.apply(w, TITLE, darkNow) { ok ->
                    javax.swing.SwingUtilities.invokeLater {
                        if (ok) {
                            backdrop = Backdrop.Vibrancy
                            failed = false
                        } else if (backdrop != Backdrop.Vibrancy) {
                            failed = true
                        }
                    }
                }
            }
            // AppKit may reset the window's style when it is shown, resized into or out of full screen, or focused;
            // each time the title bar and the blur are put back (it is cheap and does nothing when all is in place).
            val events = object : java.awt.event.WindowAdapter() {
                override fun windowOpened(e: java.awt.event.WindowEvent) = restyle()
                override fun windowActivated(e: java.awt.event.WindowEvent) = restyle()
                override fun windowStateChanged(e: java.awt.event.WindowEvent) = restyle()
            }
            w.addWindowListener(events)
            w.addWindowStateListener(events)
            if (w.isShowing) restyle()
            onDispose {
                w.removeWindowListener(events)
                w.removeWindowStateListener(events)
            }
        }
        // No answer from the system in time: ATOM's own window buttons, so the window can always be closed and moved.
        LaunchedEffect(window) {
            kotlinx.coroutines.delay(3_000)
            if (backdrop != Backdrop.Vibrancy) failed = true
        }
        if (probe != null) LaunchedEffect(window) { probe(window, { backdrop }, close) }
        val fullScreen = state.placement == WindowPlacement.Fullscreen
        val chrome = when {
            fullScreen -> Chrome.None
            failed -> Chrome(top = 28.dp, strip = { MacButtons(this, state, close) })
            else -> Chrome(top = 28.dp)
        }
        AtomWindow(model, dark = dark, backdrop = backdrop, chrome = chrome)
    }
}

/** Close, minimise and zoom, drawn by ATOM, for a Mac window whose title bar could not be restored. */
@Composable
private fun MacButtons(scope: FrameWindowScope, state: WindowState, close: () -> Unit) {
    with(scope) {
        WindowDraggableArea(Modifier.fillMaxSize()) {
            Row(Modifier.fillMaxSize().padding(start = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                Light(Color(0xFFFF5F57), "Close", close)
                Spacer(Modifier.width(8.dp))
                Light(Color(0xFFFEBC2E), "Minimise") { state.isMinimized = true }
                Spacer(Modifier.width(8.dp))
                Light(Color(0xFF28C840), "Zoom") {
                    state.placement = if (state.placement == WindowPlacement.Maximized) WindowPlacement.Floating else WindowPlacement.Maximized
                }
            }
        }
    }
}

@Composable
private fun Light(color: Color, label: String, onClick: () -> Unit) {
    Box(Modifier.size(12.dp).clip(CircleShape).background(color).clickable(onClickLabel = label, onClick = onClick))
}

/**
 * Windows 11: the system frame stays, and Mica shows through the side bar once [WinGlass] confirms it; before that,
 * and on Windows 10, the window paints itself opaque.
 */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
private fun WindowsWindow(
    model: WindowModel,
    state: WindowState,
    icon: Painter?,
    close: () -> Unit,
    probe: (suspend (ComposeWindow, () -> Backdrop, () -> Unit) -> Unit)?,
) {
    var ready by remember { mutableStateOf(false) }
    // transparent stays true: Compose may only switch it before the window opens, and [WinGlass.prepare] has done so.
    androidx.compose.ui.awt.SwingWindow(
        onCloseRequest = close,
        state = state,
        title = TITLE,
        icon = icon,
        transparent = true,
        init = { ready = WinGlass.prepare(it) },
    ) {
        val dark = isSystemInDarkTheme()
        var backdrop by remember { mutableStateOf(Backdrop.Solid) }
        LaunchedEffect(window) { window.minimumSize = java.awt.Dimension(800, 560) }
        LaunchedEffect(window, ready, dark) {
            if (!ready) return@LaunchedEffect
            backdrop = if (backdrop == Backdrop.Mica) {
                WinGlass.setDark(window, dark)
                Backdrop.Mica
            } else if (WinGlass.apply(window, dark)) {
                Backdrop.Mica
            } else {
                WinGlass.remove(window)
                Backdrop.Solid
            }
        }
        if (probe != null) LaunchedEffect(window) { probe(window, { backdrop }, close) }
        AtomWindow(model, dark = dark, backdrop = backdrop)
    }
}

/**
 * What the window's frame takes from the content: [top] is the height of the title bar strip the content runs under
 * (the Mac's traffic lights sit there, so nothing clickable goes in it), and [strip] is drawn in that strip when ATOM
 * draws its own window buttons.
 */
@Immutable
internal class Chrome(val top: Dp = 0.dp, val strip: (@Composable () -> Unit)? = null) {
    companion object {
        val None = Chrome()
    }
}

/** The places in the window, picked in the side bar. */
internal enum class Pane { Chat, Chats, Tasks, Memory, Phone, Ai }

/**
 * The whole window: the first-run steps until a phone is linked and an AI chosen (or they are skipped), then a side
 * bar with the chat, the phone and the AI. [autoPair] shows a pairing code as soon as the first-run steps open;
 * [aiDialog] opens with the AI choice showing. [dark] follows the system; [backdrop] says whether the system's glass is
 * behind the window (then the side bar lets it show).
 */
@Composable
internal fun AtomWindow(
    model: WindowModel,
    start: Pane = Pane.Chat,
    autoPair: Boolean = true,
    aiDialog: Boolean = false,
    offlineDialog: Boolean = false,
    dark: Boolean = isSystemInDarkTheme(),
    backdrop: Backdrop = Backdrop.Solid,
    chrome: Chrome = Chrome.None,
) {
    val s by model.state.collectAsState()
    var pane by remember { mutableStateOf(start) }
    var showAi by remember { mutableStateOf(aiDialog) }
    var showOffline by remember { mutableStateOf(offlineDialog) }
    var setup by remember { mutableStateOf(!s.setupSeen && (s.phones.isEmpty() || s.ai == null)) }
    LaunchedEffect(s.question) { if (s.question != null) { setup = false; pane = Pane.Chat } }
    DesktopTheme(dark, backdrop) {
        Box(Modifier.fillMaxSize().background(Ink.Window)) {
            if (setup) {
                Box(Modifier.fillMaxSize().background(Ink.Page)) {
                    Setup(
                        model, s, autoPair, chrome, chooseAi = { showAi = true }, chooseOffline = { showOffline = true },
                        done = { setup = false; model.finishSetup() },
                    )
                }
            } else {
                Row(Modifier.fillMaxSize()) {
                    SideBar(model, s, pane, chrome) { pane = it }
                    Box(Modifier.weight(1f).fillMaxHeight().background(Ink.Page)) {
                        when (pane) {
                            Pane.Chat -> ChatPane(model, s, chrome, chooseAi = { showAi = true }, linkPhone = { pane = Pane.Phone })
                            Pane.Chats -> ChatsPane(model, s, chrome, openChat = { pane = Pane.Chat })
                            Pane.Tasks -> TasksPane(model, s, chrome, newTask = { model.draft(NEW_TASK_DRAFT); pane = Pane.Chat })
                            Pane.Memory -> MemoryPane(model, s, chrome, linkPhone = { pane = Pane.Phone })
                            Pane.Phone -> PhonePane(model, s, chrome)
                            Pane.Ai -> AiPane(model, s, chrome, chooseAi = { showAi = true }, chooseOffline = { showOffline = true })
                        }
                        // The edge between the side bar and the page.
                        Box(Modifier.width(1.dp).fillMaxHeight().background(Ink.Edge))
                    }
                }
            }
            chrome.strip?.let { strip -> Box(Modifier.fillMaxWidth().height(chrome.top)) { strip() } }
            AiDialog(model, s.ai, showAi) { showAi = false }
            OfflineDialog(model, s, showOffline) { showOffline = false }
        }
    }
}

/** The side bar: the places, each with how it stands (the phone connected or not, the AI in use). */
@Composable
private fun SideBar(model: WindowModel, s: WindowModel.State, pane: Pane, chrome: Chrome, go: (Pane) -> Unit) {
    Column(Modifier.width(248.dp).fillMaxHeight().padding(horizontal = 12.dp).padding(top = chrome.top + 14.dp, bottom = 14.dp)) {
        Row(Modifier.padding(horizontal = 8.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Coin(32.dp)
            Spacer(Modifier.width(10.dp))
            Text("ATOM", style = Type.Title, color = Ink.Text)
        }
        Spacer(Modifier.height(20.dp))
        NavItem(Glyphs.Chat, Color(0xFF3482FF), "Chat", null, null, pane == Pane.Chat) { go(Pane.Chat) }
        Spacer(Modifier.height(2.dp))
        NavItem(Glyphs.History, Color(0xFF5E9CE6), "Past chats", null, null, pane == Pane.Chats) { go(Pane.Chats) }
        Spacer(Modifier.height(2.dp))
        val tasks = when {
            s.runningTasks.isNotEmpty() -> "Running now…"
            s.tasks.isEmpty() -> null
            else -> s.tasks.count { it.enabled && it.nextRunAt != null }.let { if (it == 1) "1 planned" else "$it planned" }
        }
        NavItem(Glyphs.Clock, Color(0xFFFF9500), "Tasks", tasks, null, pane == Pane.Tasks) { go(Pane.Tasks) }
        Spacer(Modifier.height(2.dp))
        NavItem(Glyphs.Memory, Color(0xFFFF4F79), "Memory", null, null, pane == Pane.Memory) { go(Pane.Memory) }
        Spacer(Modifier.height(14.dp))
        val (dot, status) = phoneStatus(s)
        NavItem(Glyphs.Phone, Color(0xFF30B158), "Phone", status, dot, pane == Pane.Phone) { go(Pane.Phone) }
        Spacer(Modifier.height(2.dp))
        val ai = when {
            s.offline != null -> "Setting up offline AI…"
            s.ai != null -> s.ai.label + s.ai.model.takeIf { it.isNotBlank() }?.let { " · $it" }.orEmpty()
            else -> "Not chosen yet"
        }
        NavItem(Glyphs.Spark, Color(0xFF8E5CF6), "AI", ai, if (s.ai != null) Ink.Green else Ink.Amber, pane == Pane.Ai) { go(Pane.Ai) }
        Spacer(Modifier.weight(1f))
        Row(Modifier.padding(horizontal = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Glyphs.Computer, null, Modifier.size(16.dp), tint = Ink.Faint)
            Spacer(Modifier.width(8.dp))
            Text(model.computerName, style = Type.Small, color = Ink.Muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

/** How the phone stands, as a dot colour and a few words. */
@Composable
internal fun phoneStatus(s: WindowModel.State): Pair<Color, String> = when {
    s.connected.isNotEmpty() -> Ink.Green to "${s.connected.joinToString()} · Connected"
    s.phones.isEmpty() -> Ink.Faint to "No phone linked"
    else -> Ink.Amber to "Not connected"
}

/** A place in the side bar: a coloured tile as on the phone's settings, its name, and how it stands. */
@Composable
private fun NavItem(icon: ImageVector, tile: Color, title: String, status: String?, dot: Color?, selected: Boolean, onClick: () -> Unit) {
    val hover = remember { MutableInteractionSource() }
    val hovered by hover.collectIsHoveredAsState()
    val fill = when {
        selected -> Ink.Selected
        hovered -> Ink.Hover
        else -> Color.Transparent
    }
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(fill).hoverable(hover)
            .clickable(onClick = onClick).pointerHoverIcon(PointerIcon.Hand).padding(horizontal = 10.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(30.dp).clip(RoundedCornerShape(9.dp)).background(tile), contentAlignment = Alignment.Center) {
            Icon(icon, null, Modifier.size(18.dp), tint = Color.White)
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(title, style = Type.RowStrong, color = Ink.Text)
            if (status != null) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (dot != null) {
                        Dot(dot, 6.dp)
                        Spacer(Modifier.width(6.dp))
                    }
                    Text(status, style = Type.Small, color = Ink.Muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}

/** The AI choice: an AI shared from the phone, or a provider, its model and the key from the user's account there. */
@Composable
internal fun AiDialog(model: WindowModel, current: DesktopAi?, show: Boolean, close: () -> Unit) {
    val providers = atom.llm.cloud.Providers.all
    var provider by remember(show) { mutableStateOf(current?.provider?.takeIf { atom.llm.cloud.Providers.byId(it) != null } ?: providers.first().id) }
    var modelName by remember(show) { mutableStateOf(current?.model.orEmpty()) }
    var key by remember(show) { mutableStateOf("") }
    var error by remember(show) { mutableStateOf<String?>(null) }
    val shared = current?.shared().orEmpty()
    WindowDialog(
        show = show,
        title = "Choose an AI",
        summary = if (shared.size > 1) null else "Pick a provider, then paste the key from your account with them.",
        onDismissRequest = close,
        largeScreen = true,
        maxWidth = 460.dp,
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (shared.size > 1) {
                Text("From ${current?.fromPhone}", style = Type.Label, color = Ink.Muted)
                shared.forEach { p ->
                    val now = p.id == current?.provider
                    SoftButton(
                        "${p.name}, ${p.model.ifBlank { "its usual model" }}" + if (now) " (in use)" else "",
                        onClick = { model.useShared(p.id); close() },
                        enabled = !now,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                Text("Or choose another AI and paste its key", style = Type.Label, color = Ink.Muted, modifier = Modifier.padding(top = 4.dp))
            }
            Group(color = Ink.Raised) {
                WindowDropdownPreference(
                    items = providers.map { it.displayName },
                    selectedIndex = providers.indexOfFirst { it.id == provider }.coerceAtLeast(0),
                    title = "Provider",
                    onSelectedIndexChange = { i -> provider = providers[i].id; modelName = "" },
                )
            }
            val usual = atom.llm.cloud.Providers.byId(provider)?.defaultModel.orEmpty()
            TextField(
                value = modelName,
                onValueChange = { modelName = it },
                label = if (usual.isNotBlank()) "Model (empty: $usual)" else "Model",
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            TextField(
                value = key,
                onValueChange = { key = it },
                label = "Key",
                singleLine = true,
                visualTransformation = PasswordVisualTransformation(),
                modifier = Modifier.fillMaxWidth(),
            )
            Row(Modifier.padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(Glyphs.Shield, null, Modifier.size(15.dp), tint = Ink.Faint)
                Spacer(Modifier.width(8.dp))
                Text("The key stays on this computer, in ATOM's own folder.", style = Type.Small, color = Ink.Muted)
            }
            error?.let { Text(it, color = Ink.Red, style = Type.Summary, modifier = Modifier.padding(horizontal = 4.dp)) }
            Row(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                SoftButton("Cancel", onClick = close, modifier = Modifier.weight(1f))
                MainButton("Save", onClick = { error = model.saveAi(provider, modelName, key); if (error == null) close() }, modifier = Modifier.weight(1f))
            }
        }
    }
}

/** The pairing code as a QR code, dark on white so any phone camera reads it. */
@Composable
internal fun Qr(text: String, modifier: Modifier) {
    val matrix = remember(text) {
        QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, 0, 0, mapOf(EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.L, EncodeHintType.MARGIN to 0))
    }
    Canvas(modifier) {
        val cell = size.minDimension / matrix.width
        for (y in 0 until matrix.height) for (x in 0 until matrix.width) {
            if (matrix[x, y]) drawRect(Color.Black, Offset(x * cell, y * cell), Size(cell + 0.5f, cell + 0.5f))
        }
    }
}
