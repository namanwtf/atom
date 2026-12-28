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

  atom-desktop pair [--host ADDRESS] [--code-out FILE]   Show a QR code; scan it in ATOM on the phone:
                                                         Settings > Linked devices > Pair a computer.
  atom-desktop serve                                     Wait for your phone, then type a tool and its
                                                         arguments, e.g. notifications_current {}
  atom-desktop mcp                                       Serve the phone's tools to an AI app on this computer
                                                         (MCP on stdio). Add it to the app as a command.
  atom-desktop phones                                    The phones linked with this computer.
  atom-desktop forget NAME                               Unlink a phone.

  Options for pair and serve: --port N (default 47110), --wait SECONDS, --run "TOOL {json}" (run and quit,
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
        else -> {
            println(USAGE)
            if (args.command != null && args.command !in setOf("help", "--help", "-h")) exitProcess(2)
        }
    }
}

private suspend fun session(args: Args, home: File, book: PhoneBook) {
    val name = args.value("--name") ?: runCatching { InetAddress.getLocalHost().hostName }.getOrNull()?.take(64) ?: "Computer"
    val hub = Hub(DesktopKey.load(home), book, name, args.value("--port")?.toInt() ?: Hub.DEFAULT_PORT)
    val waitMs = (args.value("--wait")?.toLong() ?: 300L) * 1000
    val answer = answerer(args)
    try {
        if (args.command == "pair") {
            val host = args.value("--host") ?: Hub.localAddress() ?: fail("No network address found; give one with --host.")
            val (code, paired) = hub.openPairing(host)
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

/** MCP on stdio: standard output carries only the protocol, so everything said to a person goes to standard error. */
private fun mcp(args: Args, home: File, book: PhoneBook) {
    if (book.all().isEmpty()) fail("No phone linked yet. Run: atom-desktop pair")
    val name = args.value("--name") ?: runCatching { InetAddress.getLocalHost().hostName }.getOrNull()?.take(64) ?: "Computer"
    val hub = Hub(DesktopKey.load(home), book, name, args.value("--port")?.toInt() ?: Hub.DEFAULT_PORT)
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
        val FLAGS = setOf("--yes", "--no")
    }
}

