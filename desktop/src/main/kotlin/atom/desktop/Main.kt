package atom.desktop

import atom.core.tool.Tool
import atom.linked.Fingerprints
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import java.io.File
import java.net.InetAddress
import kotlin.system.exitProcess

private const val USAGE = """ATOM on this computer, linked with ATOM on your phone.

  atom-desktop                                           Open ATOM's window (or: atom-desktop window).
  atom-desktop pair [--host ADDRESS] [--code-out FILE]   Show a QR code; scan it in ATOM on the phone:
                                                         Settings > Linked devices > Pair a computer.
  atom-desktop serve                                     Wait for your phone, then type a tool and its
                                                         arguments, e.g. notifications_current {}
  atom-desktop ai PROVIDER [MODEL]                       Choose the AI for chat (e.g. deepseek, openai, anthropic,
                                                         gemini) and type its key; kept on this computer only.
  atom-desktop chat                                      Talk to ATOM here; it uses your phone's tools.
  atom-desktop mcp                                       Serve the phone's tools to an AI app on this computer
                                                         (MCP on stdio). Add it to the app as a command.
  atom-desktop phones                                    The phones linked with this computer.
  atom-desktop forget NAME                               Unlink a phone.

  Options for pair, serve, chat and mcp: --port N (default 47110), --no-announce (do not tell phones on this network
  where this computer is), --wait SECONDS, --run "TOOL {json}" (run and quit,
  more than once allowed), --yes or --no (answer the phone's questions without asking).
  ATOM keeps its key and the linked phones in ATOM_DESKTOP_HOME, or in your user folder."""

fun main(argv: Array<String>) {
    val args = Args(argv.toList())
    val home = File(System.getenv("ATOM_DESKTOP_HOME") ?: defaultHome())
    val book = PhoneBook(File(home, "phones.json"))
    when (args.command) {
        "phones" -> {
            if (book.all().isEmpty()) println("No phone linked yet. Run: atom-desktop pair")
            book.all().forEach { println("${it.name}  key ${it.fingerprint.take(16)}") }
        }
        "forget" -> {
            val target = args.positional.getOrNull(0) ?: fail("Say which phone: atom-desktop forget NAME")
            println(if (book.remove(target)) "Unlinked $target." else "No linked phone called $target.")
        }
        "pair", "serve" -> runBlocking { session(args, home, book) }
        "mcp" -> runBlocking { mcp(args, home, book) }
        "ai" -> chooseAi(args, home)
        "chat" -> runBlocking { chat(args, home, book) }
        // Not in the usage text: the packaging run checks with it that a packaged app, with its own Java inside,
        // can draw the window and open the link port.
        "selftest" -> {
            selfTest()
            println("ATOM self-test passed")
            exitProcess(0)
        }
        "glasscheck" -> {
            glassCheck(args.positional.getOrNull(0) ?: "glass-real")
            exitProcess(0)
        }
        "window", null -> {
            if (args.command == null && java.awt.GraphicsEnvironment.isHeadless()) {
                println(USAGE)
                return
            }
            if (java.awt.GraphicsEnvironment.isHeadless()) fail("This computer has no screen for a window; use the commands below.\n$USAGE")
            val name = args.value("--name") ?: runCatching { InetAddress.getLocalHost().hostName }.getOrNull()?.take(64) ?: "Computer"
            val sharing = SharingStore(File(home, SHARING_FILE))
            val hub = openHub(args, home, book, name, sharing)
            runWindow(home, book, hub, sharing)
        }
        else -> {
            println(USAGE)
            if (args.command != null && args.command !in setOf("help", "--help", "-h")) exitProcess(2)
        }
    }
}

private suspend fun session(args: Args, home: File, book: PhoneBook) {
    val name = args.value("--name") ?: runCatching { InetAddress.getLocalHost().hostName }.getOrNull()?.take(64) ?: "Computer"
    val hub = openHub(args, home, book, name)
    val waitMs = (args.value("--wait")?.toLong() ?: 300L) * 1000
    val answer = answerer(args)
    try {
        if (args.command == "pair") {
            val addresses = args.value("--host")?.let { listOf(it) } ?: Hub.localAddresses()
            val host = addresses.firstOrNull() ?: fail("No network address found; give one with --host.")
            val (code, paired) = hub.openPairing(host, alsoAt = addresses.drop(1))
            val text = code.encode()
            args.value("--code-out")?.let { File(it).writeText(text) }
            println(TerminalQr.render(text, ansi = System.console() != null))
            println("In ATOM on your phone: Settings > Linked devices > Pair a computer, and scan this code.")
            println("This computer: $name, key ${Fingerprints.short(hub.fingerprint)}, port ${hub.port}. The code works for 5 minutes.")
            val d = kotlinx.coroutines.withTimeoutOrNull(waitMs) { paired.await() } ?: fail("No phone paired in time.")
            println("Paired with ${d.name}.")
        } else if (book.all().isEmpty()) {
            fail("No phone linked yet. Run: atom-desktop pair")
        }
        println("Waiting for your phone to connect (Linked devices must be on there)…")
        val (phoneName, peer) = hub.phone(timeoutMs = waitMs) ?: fail("The phone did not connect in time.")
        val tools = peer.remoteTools("")
        println("Connected to $phoneName. It offers: ${tools.joinToString(", ") { it.spec.name }.ifEmpty { "nothing (see Settings > Linked devices on the phone)" }}")
        val runs = args.values("--run")
        if (runs.isNotEmpty()) {
            var failed = false
            runs.forEach { line -> if (!call(tools, line, answer)) failed = true }
            peer.close("done")
            if (failed) exitProcess(1)
            return
        }
        while (!peer.closed) {
            print("> ")
            val line = Console.line() ?: break
            when (line.trim()) {
                "" -> Unit
                "quit", "exit" -> break
                "tools" -> tools.forEach { println("${it.spec.name}: ${it.spec.description}") }
                else -> call(tools, line, answer)
            }
        }
        peer.close("done")
    } finally {
        hub.stop()
    }
}

private fun chooseAi(args: Args, home: File) {
    val id = args.positional.getOrNull(0) ?: fail("Say which AI: atom-desktop ai PROVIDER [MODEL]. Providers: " + atom.llm.cloud.Providers.all.joinToString(", ") { it.id })
    val provider = atom.llm.cloud.Providers.byId(id) ?: fail("ATOM does not know $id. Providers: " + atom.llm.cloud.Providers.all.joinToString(", ") { it.id })
    val model = args.positional.getOrNull(1) ?: provider.defaultModel
    val key = System.console()?.readPassword("Key for ${provider.displayName} (not shown): ")?.let { String(it) }
        ?: run { print("Key for ${provider.displayName}: "); Console.line() }
    if (key.isNullOrBlank()) fail("No key given; nothing changed.")
    DesktopAi.save(home, DesktopAi(provider.id, model, key.trim()))
    println("Chat will use ${provider.displayName}, model $model. The key stays in ${home.absolutePath} only.")
}

private suspend fun chat(args: Args, home: File, book: PhoneBook) {
    val ai = DesktopAi.load(home) ?: fail("Choose an AI first: atom-desktop ai PROVIDER [MODEL]")
    if (book.all().isEmpty()) fail("No phone linked yet. Run: atom-desktop pair")
    val name = args.value("--name") ?: runCatching { InetAddress.getLocalHost().hostName }.getOrNull()?.take(64) ?: "Computer"
    val hub = openHub(args, home, book, name)
    val answer = answerer(args)
    try {
        println("Waiting for your phone to connect (Linked devices must be on there)…")
        val first = hub.phone(timeoutMs = (args.value("--wait")?.toLong() ?: 120L) * 1000)
        println(if (first != null) "Connected to ${first.first}. Type your message; quit to stop." else "The phone is not connected; chat works, without the phone's tools.")
        var peer = first?.second
        var tools: List<Tool> = peer?.remoteTools("").orEmpty()
        val chat = DesktopChat(ai.engine(), ai.model, {
            if (peer?.closed != false) {
                peer = hub.phone(timeoutMs = 2_000)?.second
                tools = peer?.remoteTools("").orEmpty()
            }
            tools
        }, first?.first ?: "phone", name)
        val ctx = object : atom.core.tool.ToolContext {
            override val taskId = "desktop-chat"
            override suspend fun confirm(action: String): Boolean = answer(action)
        }
        val runs = args.values("--say")
        val inputs = if (runs.isNotEmpty()) runs.iterator() else generateSequence { print("\nyou> "); Console.line() }.iterator()
        while (inputs.hasNext()) {
            val line = inputs.next().trim()
            if (line.isEmpty()) continue
            if (line == "quit" || line == "exit") break
            print("atom> ")
            val reply = chat.send(line, ctx, onText = { print(it); System.out.flush() }, onStep = { println("\n  [on the phone: $it]") })
            println()
            if (runs.isNotEmpty()) println("ANSWER ${reply.replace("\n", " / ")}")
        }
        peer?.close("done")
    } finally {
        hub.stop()
    }
}

/** MCP on stdio: standard output carries only the protocol, so everything said to a person goes to standard error. */
private fun mcp(args: Args, home: File, book: PhoneBook) {
    if (book.all().isEmpty()) fail("No phone linked yet. Run: atom-desktop pair")
    val name = args.value("--name") ?: runCatching { InetAddress.getLocalHost().hostName }.getOrNull()?.take(64) ?: "Computer"
    val hub = openHub(args, home, book, name)
    System.err.println("ATOM: waiting for ${book.all().joinToString { it.name }} on port ${hub.port}.")
    try {
        McpStdio(System.`in`.bufferedReader(), System.out, { wait -> hub.phone(timeoutMs = wait)?.second }).run()
    } finally {
        hub.stop()
    }
}

/** "TOOL {json}": runs it and prints the result; false when it failed. */
private suspend fun call(tools: List<Tool>, line: String, answer: (String) -> Boolean): Boolean {
    val name = line.trim().substringBefore(' ')
    val rest = line.trim().substringAfter(' ', "{}").ifBlank { "{}" }
    val tool = tools.firstOrNull { it.spec.name == name }
    if (tool == null) {
        println("RESULT $name ERROR The phone does not offer $name.")
        return false
    }
    val json = runCatching { Json.parseToJsonElement(rest).jsonObject }.getOrElse {
        println("RESULT $name ERROR Arguments must be a JSON object.")
        return false
    }
    val r = runTool(tool, json, answer)
    println("RESULT $name ${if (r.isError) "ERROR" else "OK"} ${r.text.replace("\n", " / ")}")
    return !r.isError
}

private fun answerer(args: Args): (String) -> Boolean = when {
    args.flag("--yes") -> { action -> println("QUESTION $action -> yes"); true }
    args.flag("--no") -> { action -> println("QUESTION $action -> no"); false }
    else -> { action ->
        print("$action\nAllow? [y/N] ")
        Console.line()?.trim()?.lowercase() in setOf("y", "yes")
    }
}

/** One reader for the prompt and the questions, so they never compete for the same input. */
private object Console {
    private val reader = System.`in`.bufferedReader()

    @Synchronized
    fun line(): String? = reader.readLine()
}

private fun defaultHome(): String {
    val os = System.getProperty("os.name").lowercase()
    val user = System.getProperty("user.home")
    return when {
        os.contains("win") -> (System.getenv("APPDATA") ?: user) + "\\ATOM"
        os.contains("mac") -> "$user/Library/Application Support/ATOM"
        else -> (System.getenv("XDG_CONFIG_HOME") ?: "$user/.config") + "/atom"
    }
}

private fun fail(message: String): Nothing {
    System.err.println(message)
    exitProcess(1)
}

/** argv: a command, then options (--key value, or a lone flag) and plain words. */
private const val SHARING_FILE = "sharing.json"

/**
 * The hub for every command. It offers the linked phone this computer's tools as chosen in the window
 * ([SHARING_FILE]: opening links is on, files and the terminal are off until switched on there).
 */
private fun openHub(args: Args, home: File, book: PhoneBook, name: String, sharing: SharingStore = SharingStore(File(home, SHARING_FILE))): Hub =
    Hub(
        DesktopKey.load(home), book, name, args.value("--port")?.toInt() ?: Hub.DEFAULT_PORT,
        announce = !args.flag("--no-announce"),
        tools = ComputerTools({ sharing.get() }, computerName = name)::offered,
        // Not in the usage text: the phone tests give the address where the test phone waits to be dialled.
        alsoTry = args.values("--phone-at").mapNotNull { at ->
            val port = at.substringAfterLast(':').toIntOrNull()?.takeIf { it in 1..65535 }
            val host = at.substringBeforeLast(':', "")
            if (port == null || host.isBlank()) null else host to port
        },
    ).also { hub -> hub.onSetup = { phone, setup -> DesktopAi.applySetup(home, phone, setup).note.also(::println) } }

private class Args(list: List<String>) {
    val command: String? = list.firstOrNull()
    private val options = mutableListOf<Pair<String, String?>>()
    val positional = mutableListOf<String>()

    init {
        var i = 1
        while (i < list.size) {
            val a = list[i]
            if (a.startsWith("--")) {
                val v = list.getOrNull(i + 1)?.takeIf { !it.startsWith("--") && a !in FLAGS }
                options += a to v
                i += if (v != null) 2 else 1
            } else {
                positional += a
                i++
            }
        }
    }

    fun value(k: String): String? = options.lastOrNull { it.first == k }?.second
    fun values(k: String): List<String> = options.filter { it.first == k }.mapNotNull { it.second }
    fun flag(k: String): Boolean = options.any { it.first == k }

    companion object {
        val FLAGS = setOf("--yes", "--no", "--no-announce")
    }
}

