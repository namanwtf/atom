package atom.desktop

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.painter.BitmapPainter
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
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
private fun appIcon(): Painter? = runCatching {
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
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    // The chat here is the user at this computer: it may use the computer's own files, terminal and screen, asking in the
    // window before anything risky, whatever the phone is allowed.
    val own = ComputerTools({ Sharing(files = true, changeFiles = true, open = true, terminal = true, screen = true) }, computerName = hub.name, local = true)
    val model = WindowModel(home, book, hub, scope, sharing, own::offered)
    try {
        application {
            Window(
                onCloseRequest = ::exitApplication,
                title = "ATOM",
                icon = remember { appIcon() },
                state = rememberWindowState(size = DpSize(980.dp, 680.dp)),
            ) {
                MaterialTheme(colorScheme = darkColorScheme()) {
                    Surface(Modifier.fillMaxSize()) { AtomWindow(model) }
                }
            }
        }
    } finally {
        scope.cancel()
        hub.stop()
    }
}

@Composable
internal fun AtomWindow(model: WindowModel) {
    val s by model.state.collectAsState()
    var showAi by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxSize()) {
        Column(Modifier.width(300.dp).fillMaxHeight().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
          // Everything but the AI button scrolls, so the code and the switches fit a small window.
          Column(Modifier.weight(1f).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("ATOM", fontSize = 28.sp, fontWeight = FontWeight.Light)
            Text("This computer: ${model.computerName}", style = MaterialTheme.typography.bodySmall)
            HorizontalDivider()
            Text("Your phone", fontWeight = FontWeight.SemiBold)
            Text(
                when {
                    s.connected.isNotEmpty() -> "Connected to ${s.connected.joinToString()}"
                    s.phones.isEmpty() -> "No phone linked yet. Pair one to use it from here."
                    else -> "Not connected. On the phone: Settings > Linked devices, switch on."
                },
                style = MaterialTheme.typography.bodyMedium,
            )
            s.phones.forEach { p ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(p.name, Modifier.weight(1f))
                    TextButton(onClick = { model.forget(p.name) }) { Text("Unlink") }
                }
            }
            if (s.pairingCode == null) {
                Button(onClick = { model.startPairing() }) { Text("Pair a phone") }
            } else {
                Qr(s.pairingCode!!, Modifier.size(220.dp))
                Text(
                    "In ATOM on your phone: Settings > Linked devices > Pair a computer, and scan this code. " +
                        "It works for 5 minutes. The phone and this computer need the same Wi-Fi (or the same VPN, such as Tailscale).",
                    style = MaterialTheme.typography.bodySmall,
                )
                OutlinedButton(onClick = { model.cancelPairing() }) { Text("Cancel") }
            }
            s.pairingNote?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
            s.sharing?.let { sh ->
                HorizontalDivider()
                Text("What your phone may use here", fontWeight = FontWeight.SemiBold)
                Share("Open links and files", sh.open) { model.setSharing(sh.copy(open = it)) }
                Share("See files in Documents, Downloads and Desktop", sh.files) { model.setSharing(sh.copy(files = it)) }
                if (sh.files) Share("Save files there", sh.changeFiles) { model.setSharing(sh.copy(changeFiles = it)) }
                Share("Run terminal commands (asks on the phone every time)", sh.terminal) { model.setSharing(sh.copy(terminal = it)) }
                Share("See this screen and click and type on it", sh.screen) { model.setSharing(sh.copy(screen = it)) }
            }
          }
            OutlinedButton(onClick = { showAi = true }) {
                Text(s.ai?.let { "AI: ${it.label}, ${it.model}" + (it.fromPhone?.let { p -> " (from $p)" } ?: "") } ?: "Choose an AI")
            }
            OutlinedButton(onClick = { model.useOffline() }, enabled = s.offline == null) { Text("Offline AI") }
            s.offline?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
        }
        Box(Modifier.width(1.dp).fillMaxHeight().background(MaterialTheme.colorScheme.outlineVariant))
        ChatPane(model, s, Modifier.weight(1f).fillMaxHeight())
    }
    if (showAi) AiDialog(model, s.ai) { showAi = false }
    s.question?.let { q ->
        AlertDialog(
            onDismissRequest = {},
            title = { Text("Your phone asks") },
            text = { Text(q.action) },
            confirmButton = { Button(onClick = { model.answer(true) }) { Text("Allow") } },
            dismissButton = { TextButton(onClick = { model.answer(false) }) { Text("Don't allow") } },
        )
    }
}

@Composable
private fun Share(label: String, on: Boolean, change: (Boolean) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
        Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
        Switch(checked = on, onCheckedChange = change)
    }
}

@Composable
private fun ChatPane(model: WindowModel, s: WindowModel.State, modifier: Modifier) {
    var input by remember { mutableStateOf("") }
    val list = rememberLazyListState()
    LaunchedEffect(s.lines.size) { if (s.lines.isNotEmpty()) list.animateScrollToItem(s.lines.size - 1) }
    Column(modifier.padding(16.dp)) {
        if (s.lines.isEmpty()) {
            Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                Text(
                    if (s.ai == null) "Choose an AI, then ask anything. ATOM uses your phone when it needs to."
                    else "Ask anything, for example \"How much battery does my phone have?\"",
                    style = MaterialTheme.typography.bodyLarge,
                )
            }
        } else {
            LazyColumn(Modifier.weight(1f).fillMaxWidth(), state = list, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                items(s.lines) { line -> Bubble(line) }
            }
        }
        Spacer(Modifier.height(8.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            val send = { model.send(input); input = "" }
            OutlinedTextField(
                value = input,
                onValueChange = { input = it },
                modifier = Modifier.weight(1f).onPreviewKeyEvent {
                    if (it.type == KeyEventType.KeyDown && it.key == Key.Enter && !it.isShiftPressed) { send(); true } else false
                },
                placeholder = { Text(if (s.working) "ATOM is working…" else "Message ATOM") },
                enabled = !s.working,
            )
            Spacer(Modifier.width(8.dp))
            Button(onClick = send, enabled = !s.working && input.isNotBlank()) { Text("Send") }
            if (s.lines.isNotEmpty()) {
                Spacer(Modifier.width(8.dp))
                OutlinedButton(onClick = { model.newChat() }, enabled = !s.working) { Text("New chat") }
            }
        }
    }
}

@Composable
private fun Bubble(line: WindowModel.Line) {
    val c = MaterialTheme.colorScheme
    when (line.who) {
        WindowModel.Who.Step, WindowModel.Who.Note ->
            Text(line.text, style = MaterialTheme.typography.bodySmall, color = c.onSurfaceVariant)
        else -> {
            val you = line.who == WindowModel.Who.You
            Row(Modifier.fillMaxWidth(), horizontalArrangement = if (you) Arrangement.End else Arrangement.Start) {
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = if (you) c.primaryContainer else c.surfaceVariant,
                    modifier = Modifier.fillMaxWidth(0.8f, you),
                ) { Text(line.text, Modifier.padding(12.dp)) }
            }
        }
    }
}

/** A bubble of ATOM's answer may be wide; the user's own stays at its text width. */
private fun Modifier.fillMaxWidth(fraction: Float, wrap: Boolean): Modifier = if (wrap) this else fillMaxWidth(fraction)

@Composable
private fun AiDialog(model: WindowModel, current: DesktopAi?, close: () -> Unit) {
    val providers = atom.llm.cloud.Providers.all
    var provider by remember { mutableStateOf(current?.provider ?: providers.first().id) }
    var modelName by remember { mutableStateOf(current?.model ?: "") }
    var key by remember { mutableStateOf("") }
    var open by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    AlertDialog(
        onDismissRequest = close,
        title = { Text("The AI for chat") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                val shared = current?.shared().orEmpty()
                if (shared.size > 1) {
                    Text("From ${current?.fromPhone}:", style = MaterialTheme.typography.titleSmall)
                    shared.forEach { p ->
                        val now = p.id == current?.provider
                        OutlinedButton(onClick = { model.useShared(p.id); close() }, enabled = !now) {
                            Text("${p.name}, ${p.model.ifBlank { "its usual model" }}" + if (now) " (in use)" else "")
                        }
                    }
                    Text("Or choose another AI and paste its key:", style = MaterialTheme.typography.titleSmall)
                }
                Box {
                    OutlinedButton(onClick = { open = true }) {
                        Text(atom.llm.cloud.Providers.byId(provider)?.displayName ?: provider)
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
                )
                OutlinedTextField(
                    value = key,
                    onValueChange = { key = it },
                    label = { Text("Key") },
                    visualTransformation = PasswordVisualTransformation(),
                )
                Text("The key stays on this computer only, in ATOM's own folder.", style = MaterialTheme.typography.bodySmall)
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = {
            Button(onClick = { error = model.saveAi(provider, modelName, key); if (error == null) close() }) { Text("Save") }
        },
        dismissButton = { TextButton(onClick = close) { Text("Cancel") } },
    )
}

/** The pairing code as a QR code, dark on white so any phone camera reads it. */
@Composable
private fun Qr(text: String, modifier: Modifier) {
    val matrix = remember(text) {
        QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, 0, 0, mapOf(EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.L, EncodeHintType.MARGIN to 2))
    }
    Canvas(modifier.background(Color.White)) {
        val cell = size.minDimension / matrix.width
        for (y in 0 until matrix.height) for (x in 0 until matrix.width) {
            if (matrix[x, y]) drawRect(Color.Black, Offset(x * cell, y * cell), Size(cell + 0.5f, cell + 0.5f))
        }
    }
}
