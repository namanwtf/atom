package atom.desktop

import atom.core.io.deleteTreeNoFollow
import atom.core.tool.Risk
import atom.core.tool.Tool
import atom.linked.LinkDialer
import atom.linked.LinkedDevice
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.File
import java.net.URI
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ComputerToolsTest {
    private val dir: File = Files.createTempDirectory("atom-computer-tools").toFile()
    private val docs = File(dir, "home/Documents").apply { mkdirs() }
    private val downloads = File(dir, "home/Downloads").apply { mkdirs() }
    private val secret = File(dir, "home/.ssh").apply { mkdirs(); File(this, "id").writeText("private key") }
    private val opened = mutableListOf<URI>()

    @AfterTest
    fun cleanUp() {
        dir.deleteTreeNoFollow()
    }

    private fun tools(s: Sharing) = ComputerTools({ s }, listOf(docs, downloads), { opened += it }, "Desk")

    private fun List<Tool>.named(name: String) = assertNotNull(firstOrNull { it.spec.name == name }, "no $name in ${map { it.spec.name }}")

    private fun args(vararg pairs: Pair<String, Any>): JsonObject = buildJsonObject {
        pairs.forEach { (k, v) ->
            when (v) {
                is String -> put(k, v)
                is Int -> put(k, v)
                is Boolean -> put(k, v)
            }
        }
    }

    @Test
    fun onlyOpeningIsOnUntilTheUserSwitchesMoreOn() {
        assertEquals(listOf("computer_open"), tools(Sharing()).offered().map { it.spec.name })
        assertEquals(listOf("computer_files_list", "computer_file_read", "computer_open"), tools(Sharing(files = true)).offered().map { it.spec.name })
        // Saving needs seeing: changeFiles alone offers nothing more.
        assertEquals(listOf("computer_open"), tools(Sharing(changeFiles = true)).offered().map { it.spec.name })
        val all = tools(Sharing(files = true, changeFiles = true, terminal = true)).offered().map { it.spec.name }
        assertEquals(listOf("computer_files_list", "computer_file_read", "computer_file_write", "computer_open", "computer_run"), all)
    }

    @Test
    fun pathsStayInsideTheSharedFolders() {
        val t = tools(Sharing(files = true))
        File(docs, "a.txt").writeText("hello")
        assertNotNull(t.resolve("Documents/a.txt"))
        assertNotNull(t.resolve(File(docs, "a.txt").absolutePath))
        assertNull(t.resolve("Documents/../.ssh/id"))
        assertNull(t.resolve(File(secret, "id").absolutePath))
        assertNull(t.resolve("Pictures/x.png"))
        assertNull(t.resolve(""))
        // A link inside a shared folder that leads out of it is not followed.
        val link = File(docs, "out").toPath()
        runCatching { Files.createSymbolicLink(link, secret.toPath()) }.onSuccess {
            assertNull(t.resolve("Documents/out/id"))
            assertNull(t.resolve("Documents/out/new.txt", mustExist = false))
        }
        // A new file in a new folder inside a root is fine.
        assertNotNull(t.resolve("Documents/new/deeper/b.txt", mustExist = false))
    }

    @Test
    fun listReadAndWriteFiles() = runBlocking {
        val t = tools(Sharing(files = true, changeFiles = true)).offered()
        File(docs, "notes.txt").writeText("milk, eggs")
        File(docs, "Taxes").mkdirs()
        File(docs, ".hidden").writeText("x")

        val roots = runTool(t.named("computer_files_list"), args()) { false }
        assertEquals("Documents/\nDownloads/", roots.text)
        val list = runTool(t.named("computer_files_list"), args("path" to "Documents")) { false }
        assertTrue(list.text.startsWith("Taxes/\nnotes.txt  10 B"), list.text)
        assertFalse(".hidden" in list.text)

        val read = runTool(t.named("computer_file_read"), args("path" to "Documents/notes.txt")) { false }
        assertEquals("milk, eggs", read.text)
        assertTrue(read.sensitive)
        val out = runTool(t.named("computer_file_read"), args("path" to "Documents/../.ssh/id")) { false }
        assertTrue(out.isError && "not in a folder ATOM may use" in out.text, out.text)

        val write = t.named("computer_file_write")
        assertEquals(Risk.Act, write.riskFor(args("path" to "Documents/list.txt", "content" to "a")))
        assertEquals(Risk.Sensitive, write.riskFor(args("path" to "Documents/notes.txt", "content" to "a")))
        val saved = runTool(write, args("path" to "Documents/list.txt", "content" to "bread")) { false }
        assertFalse(saved.isError, saved.text)
        assertEquals("bread", File(docs, "list.txt").readText())
        val again = runTool(write, args("path" to "Documents/notes.txt", "content" to "gone")) { false }
        assertTrue(again.isError)
        assertEquals("milk, eggs", File(docs, "notes.txt").readText())
        runTool(write, args("path" to "Documents/notes.txt", "content" to "replaced", "overwrite" to true)) { false }
        assertEquals("replaced", File(docs, "notes.txt").readText())
    }

    @Test
    fun opensLinksAndSharedFilesOnly() = runBlocking {
        val t = tools(Sharing()).offered().named("computer_open")
        File(downloads, "slides.pdf").writeText("%PDF")
        assertFalse(runTool(t, args("target" to "https://example.com/a")) { false }.isError)
        assertFalse(runTool(t, args("target" to "Downloads/slides.pdf")) { false }.isError)
        assertTrue(runTool(t, args("target" to File(secret, "id").absolutePath)) { false }.isError)
        assertTrue(runTool(t, args("target" to "javascript:alert(1)")) { false }.isError)
        assertEquals(listOf("https", "file"), opened.map { it.scheme })
    }

    @Test
    fun terminalRunsAndStopsAtItsTimeLimit() = runBlocking {
        if (System.getProperty("os.name").orEmpty().startsWith("Windows")) return@runBlocking
        val t = tools(Sharing(terminal = true)).offered().named("computer_run")
        assertEquals(Risk.Sensitive, t.riskFor(args("command" to "ls")))
        assertTrue(assertNotNull(t.approvalRequest(args("command" to "ls"))).alwaysAsk)
        val ok = runTool(t, args("command" to "echo hi; echo err >&2")) { false }
        assertTrue("hi" in ok.text && "err" in ok.text && "exit code 0" in ok.text, ok.text)
        assertTrue(ok.sensitive)
        val bad = runTool(t, args("command" to "exit 3")) { false }
        assertTrue(bad.isError && "exit code 3" in bad.text, bad.text)
        val slow = runTool(t, args("command" to "sleep 20", "timeout_seconds" to 1)) { false }
        assertTrue("stopped after 1 s" in slow.text, slow.text)
    }

    @Test
    fun thePhoneUsesTheComputersToolsAndIsAskedBeforeTheTerminal() = runBlocking {
        if (System.getProperty("os.name").orEmpty().startsWith("Windows")) return@runBlocking
        val book = PhoneBook(File(dir, "pc/phones.json"))
        val computer = ComputerTools({ Sharing(files = true, terminal = true) }, listOf(docs, downloads), { opened += it }, "Desk")
        val hub = Hub(DesktopKey.load(File(dir, "pc")), book, "Desk", 0, tools = computer::offered)
        try {
            val phoneKey = DesktopKey.load(File(dir, "phone"))
            val (code, paired) = hub.openPairing("127.0.0.1")
            LinkDialer.pair(code, phoneKey, "Phone", { emptyList() }).close()
            paired.await()
            val phone = LinkDialer.connect("127.0.0.1", hub.port, LinkedDevice("Desk", hub.fingerprint), phoneKey, "Phone", { emptyList() })
            try {
                val remote = phone.remoteTools("")
                assertEquals(listOf("computer_files_list", "computer_file_read", "computer_open", "computer_run"), remote.map { it.spec.name })
                File(docs, "plan.txt").writeText("ship it")
                val read = runTool(remote.named("computer_file_read"), args("path" to "Documents/plan.txt")) { false }
                assertEquals("ship it", read.text)
                assertTrue(read.sensitive)

                // The computer asks the phone (the device the user is on) before the terminal, and no means no.
                val asked = mutableListOf<String>()
                val no = runTool(remote.named("computer_run"), args("command" to "touch ${File(docs, "x").absolutePath}")) { asked += it; false }
                assertTrue(no.isError, no.text)
                assertFalse(File(docs, "x").exists())
                assertEquals(1, asked.size)
                assertTrue(asked.single().startsWith("On Desk: Run in the terminal: touch"), asked.single())
                val yes = runTool(remote.named("computer_run"), args("command" to "echo linked")) { true }
                assertTrue("linked" in yes.text, yes.text)
            } finally {
                phone.close()
            }
        } finally {
            hub.stop()
        }
    }

    @Test
    fun sharingIsSavedAndReadBack() {
        val f = File(dir, "pc/sharing.json")
        assertEquals(Sharing(), SharingStore(f).get())
        SharingStore(f).set(Sharing(files = true, terminal = true))
        assertEquals(Sharing(files = true, terminal = true), SharingStore(f).get())
    }
}
