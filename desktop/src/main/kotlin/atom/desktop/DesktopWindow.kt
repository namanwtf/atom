package atom.desktop

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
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
            val scene = androidx.compose.ui.ImageComposeScene(640, 480) {
                MaterialTheme(colorScheme = darkColorScheme()) { Surface(Modifier.fillMaxSize()) { AtomWindow(model) } }
            }
            try {
                val png = scene.render().encodeToData(org.jetbrains.skia.EncodedImageFormat.PNG)?.bytes
                check(png != null && png.size > 1000) { "the window drew nothing" }
            } finally {
                scene.close()
            }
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
    // A dark title bar and the app's name in the menu bar on a Mac; ignored elsewhere.
    System.setProperty("apple.awt.application.appearance", "NSAppearanceNameDarkAqua")
    System.setProperty("apple.awt.application.name", "ATOM")
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    // The chat here is the user at this computer: it may use the computer's own files, terminal and screen, asking in the
    // window before anything risky, whatever the phone is allowed.
    val own = ComputerTools({ Sharing(files = true, changeFiles = true, open = true, terminal = true, screen = true) }, computerName = hub.name, local = true)
    // ATOM Live: the Live button and the shortcut start it; the main window steps aside so ATOM sees the user's apps.
    var mainWindow: androidx.compose.ui.window.WindowState? = null
    lateinit var live: atom.desktop.live.LiveController
    val model = WindowModel(home, book, hub, scope, sharing, own::offered, startLive = {
        mainWindow?.isMinimized = true
        live.start()
    })
    live = atom.desktop.live.LiveController(scope, { model.state.value.ai })
    atom.desktop.live.DesktopLive.controller = live
    try {
        application {
            val state = rememberWindowState(size = DpSize(1040.dp, 720.dp))
            mainWindow = state
            Window(
                onCloseRequest = ::exitApplication,
                title = "ATOM",
                icon = remember { appIcon() },
                state = state,
            ) {
                LaunchedEffect(Unit) { window.minimumSize = java.awt.Dimension(800, 560) }
                AtomWindow(model)
            }
            atom.desktop.live.LiveWindows(live)
        }
    } finally {
        atom.desktop.live.DesktopLive.controller = null
        live.end()
        scope.cancel()
        hub.stop()
    }
}

/** The places in the window, picked in the side bar. */
internal enum class Pane { Chat, Phone, Ai }

/**
 * The whole window: the first-run steps until a phone is linked and an AI chosen (or they are skipped), then a side
 * bar with the chat, the phone and the AI. [autoPair] shows a pairing code as soon as the first-run steps open;
 * [aiDialog] opens with the AI choice showing.
 */
@Composable
internal fun AtomWindow(model: WindowModel, start: Pane = Pane.Chat, autoPair: Boolean = true, aiDialog: Boolean = false) {
    val s by model.state.collectAsState()
    var pane by remember { mutableStateOf(start) }
    var showAi by remember { mutableStateOf(aiDialog) }
    var setup by remember { mutableStateOf(!s.setupSeen && (s.phones.isEmpty() || s.ai == null)) }
    LaunchedEffect(s.question) { if (s.question != null) { setup = false; pane = Pane.Chat } }
    DesktopTheme {
        Surface(Modifier.fillMaxSize(), color = Ink.Page, contentColor = Ink.Text) {
            if (setup) {
                Setup(model, s, autoPair, chooseAi = { showAi = true }, done = { setup = false; model.finishSetup() })
            } else {
                Row(Modifier.fillMaxSize()) {
                    SideBar(model, s, pane) { pane = it }
                    Box(Modifier.width(1.dp).fillMaxHeight().background(Ink.Edge))
                    Box(Modifier.weight(1f).fillMaxHeight()) {
                        when (pane) {
                            Pane.Chat -> ChatPane(model, s, chooseAi = { showAi = true }, linkPhone = { pane = Pane.Phone })
                            Pane.Phone -> PhonePane(model, s)
                            Pane.Ai -> AiPane(model, s, chooseAi = { showAi = true })
                        }
                    }
                }
            }
            if (showAi) AiDialog(model, s.ai) { showAi = false }
        }
    }
}

/** The side bar: the places, each with how it stands (the phone connected or not, the AI in use). */
@Composable
private fun SideBar(model: WindowModel, s: WindowModel.State, pane: Pane, go: (Pane) -> Unit) {
    Column(Modifier.width(224.dp).fillMaxHeight().background(Ink.Side).padding(horizontal = 12.dp, vertical = 16.dp)) {
        Row(Modifier.padding(horizontal = 8.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Coin(34.dp)
            Spacer(Modifier.width(10.dp))
            Text("ATOM", style = MaterialTheme.typography.titleLarge)
        }
        Spacer(Modifier.height(24.dp))
        NavItem(Glyphs.Chat, "Chat", null, null, pane == Pane.Chat) { go(Pane.Chat) }
        Spacer(Modifier.height(4.dp))
        val (dot, status) = phoneStatus(s)
        NavItem(Glyphs.Phone, "Phone", status, dot, pane == Pane.Phone) { go(Pane.Phone) }
        Spacer(Modifier.height(4.dp))
        val ai = when {
            s.offline != null -> "Setting up offline AI…"
            s.ai != null -> s.ai.label + s.ai.model.takeIf { it.isNotBlank() }?.let { " · $it" }.orEmpty()
            else -> "Not chosen yet"
        }
        NavItem(Glyphs.Spark, "AI", ai, if (s.ai != null) Ink.Green else Ink.Amber, pane == Pane.Ai) { go(Pane.Ai) }
        Spacer(Modifier.weight(1f))
        Row(Modifier.padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Glyphs.Computer, null, Modifier.size(16.dp), tint = Ink.Faint)
            Spacer(Modifier.width(8.dp))
            Text(model.computerName, style = MaterialTheme.typography.bodySmall, color = Ink.Faint, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

/** How the phone stands, as a dot colour and a few words. */
internal fun phoneStatus(s: WindowModel.State): Pair<Color, String> = when {
    s.connected.isNotEmpty() -> Ink.Green to "${s.connected.joinToString()} · Connected"
    s.phones.isEmpty() -> Ink.Faint to "No phone linked"
    else -> Ink.Amber to "Not connected"
}

@Composable
private fun NavItem(icon: ImageVector, title: String, status: String?, dot: Color?, selected: Boolean, onClick: () -> Unit) {
    val hover = remember { MutableInteractionSource() }
    val hovered by hover.collectIsHoveredAsState()
    val fill = when {
        selected -> Color(0x1AFFFFFF)
        hovered -> Color(0x0DFFFFFF)
        else -> Color.Transparent
    }
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(fill).hoverable(hover)
            .clickable(onClick = onClick).pointerHoverIcon(PointerIcon.Hand).padding(horizontal = 10.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, null, Modifier.size(20.dp), tint = if (selected) Ink.Text else Ink.Muted)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleSmall, color = if (selected) Ink.Text else Color(0xFFD4D4D8))
            if (status != null) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (dot != null) {
                        Dot(dot, 7.dp)
                        Spacer(Modifier.width(6.dp))
                    }
                    Text(status, style = MaterialTheme.typography.bodySmall, color = Ink.Muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}

/** The top of a place: its name, a line on what it is for, and its actions on the right. */
@Composable
internal fun PaneHeader(title: String, subtitle: String?, actions: @Composable () -> Unit = {}) {
    Row(Modifier.fillMaxWidth().padding(start = 32.dp, end = 24.dp, top = 20.dp, bottom = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.headlineSmall)
            if (subtitle != null) Text(subtitle, style = MaterialTheme.typography.bodyMedium, color = Ink.Muted)
        }
        actions()
    }
}

@Composable
internal fun AiDialog(model: WindowModel, current: DesktopAi?, close: () -> Unit) {
    val providers = atom.llm.cloud.Providers.all
    var provider by remember { mutableStateOf(current?.provider?.takeIf { atom.llm.cloud.Providers.byId(it) != null } ?: providers.first().id) }
    var modelName by remember { mutableStateOf(current?.model.orEmpty()) }
    var key by remember { mutableStateOf("") }
    var open by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val fieldColors = OutlinedTextFieldDefaults.colors(
        focusedBorderColor = Ink.Text, unfocusedBorderColor = Color(0x33FFFFFF), focusedLabelColor = Ink.Text, cursorColor = Ink.Text,
    )
    AlertDialog(
        onDismissRequest = close,
        containerColor = Ink.CardHigh,
        shape = RoundedCornerShape(22.dp),
        title = { Text("Choose an AI", style = MaterialTheme.typography.titleLarge) },
        text = {
            Column(Modifier.width(420.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                val shared = current?.shared().orEmpty()
                if (shared.size > 1) {
                    Text("From ${current?.fromPhone}", style = MaterialTheme.typography.titleSmall)
                    shared.forEach { p ->
                        val now = p.id == current?.provider
                        SoftButton(
                            "${p.name}, ${p.model.ifBlank { "its usual model" }}" + if (now) " (in use)" else "",
                            onClick = { model.useShared(p.id); close() },
                            enabled = !now,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                    Text("Or choose another AI and paste its key", style = MaterialTheme.typography.titleSmall)
                } else {
                    Text("Pick a provider, then paste the key from your account with them.", style = MaterialTheme.typography.bodyMedium, color = Ink.Muted)
                }
                Box {
                    Row(
                        Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(Ink.Raised).clickable { open = true }
                            .pointerHoverIcon(PointerIcon.Hand).padding(horizontal = 16.dp, vertical = 14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text("Provider", style = MaterialTheme.typography.labelMedium, color = Ink.Muted)
                            Text(atom.llm.cloud.Providers.byId(provider)?.displayName ?: provider, style = MaterialTheme.typography.bodyLarge)
                        }
                        Icon(Glyphs.Chevron, null, Modifier.size(20.dp), tint = Ink.Muted)
                    }
                    DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
                        providers.forEach { p ->
                            DropdownMenuItem(text = { Text(p.displayName) }, onClick = { provider = p.id; modelName = ""; open = false })
                        }
                    }
                }
                OutlinedTextField(
                    value = modelName,
                    onValueChange = { modelName = it },
                    label = { Text("Model") },
                    placeholder = { Text(atom.llm.cloud.Providers.byId(provider)?.defaultModel ?: "") },
                    singleLine = true,
                    shape = RoundedCornerShape(12.dp),
                    colors = fieldColors,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = key,
                    onValueChange = { key = it },
                    label = { Text("Key") },
                    visualTransformation = PasswordVisualTransformation(),
                    singleLine = true,
                    shape = RoundedCornerShape(12.dp),
                    colors = fieldColors,
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Glyphs.Shield, null, Modifier.size(16.dp), tint = Ink.Faint)
                    Spacer(Modifier.width(8.dp))
                    Text("The key stays on this computer, in ATOM's own folder.", style = MaterialTheme.typography.bodySmall, color = Ink.Faint)
                }
                error?.let { Text(it, color = Ink.Red, style = MaterialTheme.typography.bodyMedium) }
            }
        },
        confirmButton = { MainButton("Save", onClick = { error = model.saveAi(provider, modelName, key); if (error == null) close() }) },
        dismissButton = { LinkButton("Cancel", onClick = close) },
    )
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
