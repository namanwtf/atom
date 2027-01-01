package atom.desktop

import atom.core.llm.ContentPart
import atom.core.llm.ToolSpec
import atom.core.tool.ApprovalRequest
import atom.core.tool.Risk
import atom.core.tool.Tool
import atom.core.tool.ToolContext
import atom.core.tool.ToolResult
import atom.core.tool.optBoolean
import atom.core.tool.optInt
import atom.core.tool.optString
import atom.core.tool.schema
import atom.core.tool.string
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import java.io.File
import java.net.URI
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.text.SimpleDateFormat
import java.util.Base64
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit

/**
 * What the linked phone may use on this computer (docs/V5.md, step 5), chosen in the window. Everything but opening
 * links is off until the user switches it on.
 */
@Serializable
data class Sharing(
    val files: Boolean = false,
    val changeFiles: Boolean = false,
    val open: Boolean = true,
    val terminal: Boolean = false,
    /** Seeing this computer's screen and clicking and typing on it. */
    val screen: Boolean = false,
)

/** [Sharing] in ATOM's own folder. */
class SharingStore(private val file: File) {
    private val json = Json { ignoreUnknownKeys = true; prettyPrint = true }

    @Volatile
    private var current: Sharing = runCatching { json.decodeFromString(Sharing.serializer(), file.readText()) }.getOrDefault(Sharing())

    fun get(): Sharing = current

    @Synchronized
    fun set(s: Sharing) {
        file.parentFile?.mkdirs()
        val tmp = File(file.parentFile, file.name + ".tmp")
        tmp.writeText(json.encodeToString(Sharing.serializer(), s))
        Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING)
        current = s
    }
}

/**
 * This computer's tools for the linked phone: its files (in the folders the phone may see), opening a link or a file
 * here, and the terminal. The phone's agent calls them like its own; risky calls are put to the user on the phone,
 * where they are (LinkPeer asks the calling device), and nothing runs without a yes.
 *
 * @param roots the folders the phone may see; by default Documents, Downloads and Desktop in the user's home.
 * @param opener opens a link or a file with this computer's default app.
 */
class ComputerTools(
    private val sharing: () -> Sharing,
    private val roots: List<File> = defaultRoots(),
    private val opener: (URI) -> Unit = ::openOnDesktop,
    private val computerName: String = "this computer",
    /** For the computer's own chat (the user is here): the tools say "this computer", not "the linked computer". */
    private val local: Boolean = false,
    /** The screen to see and use, made on first use; null where there is none. */
    screen: () -> Screen? = RobotScreen::orNull,
) {
    private val here: String get() = if (local) "this computer ($computerName)" else "the linked computer ($computerName)"

    private val screenTools: ScreenTools? by lazy { screen()?.let { ScreenTools(it, here) } }

    /** The tools switched on right now; read again on every list and call. */
    fun offered(): List<Tool> {
        val s = sharing()
        return buildList {
            if (s.files) {
                add(filesList)
                add(fileRead)
                if (s.changeFiles) add(fileWrite)
            }
            if (s.open) add(openTool)
            if (s.terminal) add(terminal)
            if (s.screen) screenTools?.let { addAll(it.tools) }
            if (s.screen && !local && atom.desktop.live.DesktopLive.controller != null) add(liveTool)
        }
    }

    // ---- live ------------------------------------------------------------------------------------------------

    /** The phone starts ATOM Live here ("On my computer, show me how to…"); the user carries on at the computer. */
    private val liveTool = tool(
        "computer_live",
        "Start ATOM Live on $here, with the user sitting at it: ATOM shows them how to do something there step by step, " +
            "with a highlight on each place to click (mode \"guide\"), or does it while they watch (mode \"do\"). Use it " +
            "when the user wants something shown or done on their computer, e.g. \"on my computer, show me how to…\". " +
            "The user talks, types and answers questions there, on the computer.",
        Risk.Act,
        schema {
            string("request", "What to show or do, in the user's words", required = true)
            string("mode", "guide to show how, do to do it", enum = listOf("guide", "do"))
        },
    ) { args, _ ->
        val live = atom.desktop.live.DesktopLive.controller ?: return@tool ToolResult.error("ATOM Live is not open on $computerName.")
        val request = args.string("request").trim().ifEmpty { return@tool ToolResult.error("Say what to show or do.") }
        val mode = if (args.optString("mode") == "do") atom.desktop.live.LiveMode.Do else atom.desktop.live.LiveMode.Guide
        ToolResult.ok(live.fromPhone(request, mode, "the phone"))
    }

    // ---- files -----------------------------------------------------------------------------------------------

    private val rootPaths: List<Pair<String, Path>> get() = roots.filter { it.isDirectory }.map { it.name to it.toPath().toRealPath() }

    /**
     * [path] as a real path inside one of the roots: "Documents/a.txt", or an absolute path under a root. Links are
     * followed first, so one cannot lead out of the roots. Null when it is outside them.
     */
    internal fun resolve(path: String, mustExist: Boolean = true): Path? {
        val raw = path.trim().ifEmpty { return null }
        val candidate = File(raw).let { f ->
            if (f.isAbsolute) f.toPath() else {
                val p = raw.trim('/', '\\').ifEmpty { return null }
                val first = p.split('/', '\\').first()
                val root = rootPaths.firstOrNull { it.first.equals(first, ignoreCase = true) }?.second ?: return null
                root.resolve(p.substringAfter(first).trimStart('/', '\\'))
            }
        }.normalize()
        val real = if (Files.exists(candidate)) candidate.toRealPath() else {
            if (mustExist) return null
            val parent = candidate.parent ?: return null
            // A new file: its nearest existing folder must be inside a root.
            var existing: Path = parent
            while (!Files.exists(existing)) existing = existing.parent ?: return null
            existing.toRealPath().resolve(existing.relativize(candidate)).normalize()
        }
        return real.takeIf { r -> rootPaths.any { (_, root) -> r.startsWith(root) } }
    }

    private fun outside(path: String) = ToolResult.error(
        "$path is not in a folder ATOM may use. Those folders: ${rootPaths.joinToString { it.first }.ifEmpty { "none" }}.",
    )

    private val filesList = tool(
        "computer_files_list",
        "List a folder on $here. Without a path, lists the folders ATOM may use " +
            "(Documents, Downloads, Desktop). Paths look like \"Documents/Taxes\".",
        Risk.Read,
        schema { string("path", "Folder to list, e.g. \"Downloads\"; empty for the shared folders") },
    ) { args, _ ->
        val path = args.optString("path").orEmpty()
        if (path.isBlank()) return@tool ToolResult.ok(rootPaths.joinToString("\n") { "${it.first}/" }.ifEmpty { "No folders are shared." })
        val dir = resolve(path) ?: return@tool outside(path)
        if (!Files.isDirectory(dir)) return@tool ToolResult.error("$path is a file, not a folder.")
        val day = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.ROOT)
        val entries = dir.toFile().listFiles().orEmpty().filterNot { it.isHidden }.sortedWith(compareBy({ !it.isDirectory }, { it.name.lowercase() }))
        val lines = entries.take(MAX_ENTRIES).map { f ->
            if (f.isDirectory) "${f.name}/" else "${f.name}  ${size(f.length())}  ${day.format(Date(f.lastModified()))}"
        }
        val more = if (entries.size > MAX_ENTRIES) "\n... and ${entries.size - MAX_ENTRIES} more" else ""
        ToolResult.ok(if (lines.isEmpty()) "$path is empty." else lines.joinToString("\n") + more)
    }

    private val fileRead = tool(
        "computer_file_read",
        "Read a file on $here: text files up to 100 KB, or a picture (PNG, JPEG, WebP " +
            "up to 4 MB) to look at.",
        Risk.Read,
        schema { string("path", "File to read, e.g. \"Documents/notes.txt\"", required = true) },
    ) { args, _ ->
        val path = args.string("path")
        val file = resolve(path) ?: return@tool outside(path)
        if (!Files.isRegularFile(file)) return@tool ToolResult.error("$path is not a file.")
        val bytes = Files.size(file)
        val mime = when (file.fileName.toString().substringAfterLast('.', "").lowercase()) {
            "png" -> "image/png"
            "jpg", "jpeg" -> "image/jpeg"
            "webp" -> "image/webp"
            else -> null
        }
        if (mime != null) {
            if (bytes > MAX_IMAGE) return@tool ToolResult.error("$path is ${size(bytes)}; pictures up to ${size(MAX_IMAGE)} can be read.")
            val data = Base64.getEncoder().encodeToString(Files.readAllBytes(file))
            return@tool ToolResult("$path (${size(bytes)})", images = listOf(ContentPart.Image(mime, data)), sensitive = true)
        }
        val head = file.toFile().inputStream().use { it.readNBytes(MAX_TEXT.toInt()) }
        if (head.take(8192).any { it == 0.toByte() }) return@tool ToolResult.ok("$path is not a text file (${size(bytes)}).")
        val cut = if (bytes > MAX_TEXT) "\n\n[cut: the file is ${size(bytes)}; the first ${size(MAX_TEXT)} are shown]" else ""
        ToolResult(String(head, Charsets.UTF_8) + cut, sensitive = true)
    }

    private val fileWrite = object : Tool {
        override val spec = ToolSpec(
            "computer_file_write",
            "Write a text file on $here, in a shared folder. A file that is already there " +
                "is replaced only with overwrite=true, and the user is asked first.",
            schema {
                string("path", "File to write, e.g. \"Documents/list.txt\"", required = true)
                string("content", "The whole text of the file", required = true)
                boolean("overwrite", "Replace the file if it is already there")
            },
        )
        override val risk = Risk.Sensitive

        override fun riskFor(args: JsonObject): Risk {
            val target = args.optString("path")?.let { runCatching { resolve(it, mustExist = false) }.getOrNull() }
            return if (target != null && Files.exists(target)) Risk.Sensitive else Risk.Act
        }

        override fun approvalRequest(args: JsonObject) =
            ApprovalRequest("Replace ${args.optString("path")}", reason = "The file is already there.")

        override suspend fun run(args: JsonObject, ctx: ToolContext): ToolResult = withContext(Dispatchers.IO) {
            val path = args.string("path")
            val content = args.string("content")
            val target = resolve(path, mustExist = false) ?: return@withContext outside(path)
            if (Files.isDirectory(target)) return@withContext ToolResult.error("$path is a folder.")
            if (Files.exists(target) && args.optBoolean("overwrite") != true) {
                return@withContext ToolResult.error("$path is already there; call again with overwrite=true to replace it.")
            }
            Files.createDirectories(target.parent)
            val tmp = target.resolveSibling(".${target.fileName}.atom-tmp")
            Files.writeString(tmp, content)
            Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING)
            ToolResult.ok("Saved $path on $computerName (${size(Files.size(target))}).")
        }
    }

    // ---- open ------------------------------------------------------------------------------------------------

    private val openTool = tool(
        "computer_open",
        "Open a web link (http or https) in the browser of $here, or a file from a shared folder with its default " +
            "app, so the user sees it there.",
        Risk.Act,
        schema { string("target", "A link, e.g. \"https://example.com\", or a file, e.g. \"Downloads/slides.pdf\"", required = true) },
    ) { args, _ ->
        val target = args.string("target").trim()
        val uri = when {
            target.startsWith("https://", ignoreCase = true) || target.startsWith("http://", ignoreCase = true) ->
                runCatching { URI(target) }.getOrNull() ?: return@tool ToolResult.error("That is not a valid link.")
            else -> (resolve(target) ?: return@tool outside(target)).toUri()
        }
        runCatching { opener(uri) }.fold(
            onSuccess = { ToolResult.ok("Opened $target on $computerName.") },
            onFailure = { ToolResult.error("Could not open $target on $computerName: ${it.message}") },
        )
    }

    // ---- terminal --------------------------------------------------------------------------------------------

    private val terminal = object : Tool {
        override val spec = ToolSpec(
            "computer_run",
            "Run a command in the terminal of $here, in the user's home folder, and get " +
                "its output. ${shellName()}. The user is asked first, every time.",
            schema {
                string("command", "The command line", required = true)
                integer("timeout_seconds", "Stop it after this many seconds (default 30, at most 60)")
            },
        )
        override val risk = Risk.Sensitive
        override val timeoutMs: Long = (MAX_RUN_S + 15) * 1000L

        override fun approvalRequest(args: JsonObject) =
            ApprovalRequest("Run in the terminal: ${args.optString("command").orEmpty()}", alwaysAsk = true)

        override suspend fun run(args: JsonObject, ctx: ToolContext): ToolResult = withContext(Dispatchers.IO) {
            val command = args.string("command")
            val seconds = (args.optInt("timeout_seconds") ?: 30).coerceIn(1, MAX_RUN_S)
            val windows = System.getProperty("os.name").orEmpty().startsWith("Windows")
            val argv = if (windows) listOf("cmd.exe", "/c", command) else listOf("/bin/sh", "-c", command)
            val out = Files.createTempFile("atom-run", ".txt")
            try {
                val p = ProcessBuilder(argv).directory(File(System.getProperty("user.home")))
                    .redirectErrorStream(true).redirectOutput(out.toFile()).redirectInput(ProcessBuilder.Redirect.from(nullDevice(windows)))
                    .start()
                val done = p.waitFor(seconds.toLong(), TimeUnit.SECONDS)
                if (!done) {
                    p.descendants().forEach { it.destroyForcibly() }
                    p.destroyForcibly()
                }
                val text = Files.readString(out, Charsets.UTF_8).let { if (it.length > MAX_OUTPUT) "[...]\n" + it.takeLast(MAX_OUTPUT) else it }
                val status = if (done) "exit code ${p.exitValue()}" else "stopped after $seconds s"
                ToolResult("$ $command\n$text\n($status)", isError = done && p.exitValue() != 0, sensitive = true)
            } finally {
                Files.deleteIfExists(out)
            }
        }
    }

    private fun shellName() =
        if (System.getProperty("os.name").orEmpty().startsWith("Windows")) "It runs in cmd.exe on Windows" else "It runs in /bin/sh"

    private fun nullDevice(windows: Boolean) = File(if (windows) "NUL" else "/dev/null")

    companion object {
        const val MAX_ENTRIES = 300
        const val MAX_TEXT = 100L * 1024
        const val MAX_IMAGE = 4L * 1024 * 1024
        const val MAX_OUTPUT = 16_000
        /** Kept short: the phone waits at most two minutes for a call, the user's answer to the question included. */
        const val MAX_RUN_S = 60

        fun defaultRoots(): List<File> {
            val home = File(System.getProperty("user.home"))
            return listOf("Documents", "Downloads", "Desktop").map { File(home, it) }
        }

        private fun size(n: Long): String = when {
            n < 1024 -> "$n B"
            n < 1024 * 1024 -> "${n / 1024} KB"
            else -> String.format(Locale.ROOT, "%.1f MB", n / (1024.0 * 1024))
        }

        /** Opens with the computer's default app: the desktop API, or the system's own open command. */
        fun openOnDesktop(uri: URI) {
            val desktop = runCatching { java.awt.Desktop.getDesktop() }.getOrNull()
            if (desktop != null && uri.scheme.startsWith("http") && desktop.isSupported(java.awt.Desktop.Action.BROWSE)) {
                desktop.browse(uri)
                return
            }
            if (desktop != null && uri.scheme == "file" && desktop.isSupported(java.awt.Desktop.Action.OPEN)) {
                desktop.open(File(uri))
                return
            }
            val os = System.getProperty("os.name").orEmpty()
            val target = if (uri.scheme == "file") File(uri).path else uri.toString()
            val argv = when {
                os.startsWith("Windows") -> listOf("rundll32", "url.dll,FileProtocolHandler", target)
                os.startsWith("Mac") -> listOf("open", target)
                else -> listOf("xdg-open", target)
            }
            ProcessBuilder(argv).start()
        }
    }
}

private fun tool(
    name: String,
    description: String,
    risk: Risk,
    parameters: JsonObject,
    body: suspend (JsonObject, ToolContext) -> ToolResult,
): Tool = object : Tool {
    override val spec = ToolSpec(name, description, parameters)
    override val risk = risk
    override suspend fun run(args: JsonObject, ctx: ToolContext): ToolResult = withContext(Dispatchers.IO) { body(args, ctx) }
}
