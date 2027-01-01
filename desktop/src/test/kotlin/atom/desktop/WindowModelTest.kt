package atom.desktop

import atom.core.io.deleteTreeNoFollow
import atom.core.llm.ToolSpec
import atom.core.tool.Risk
import atom.core.tool.Tool
import atom.core.tool.ToolContext
import atom.core.tool.ToolResult
import atom.linked.LinkDialer
import atom.linked.PairingCode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.File
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class WindowModelTest {
    private val dir: File = Files.createTempDirectory("atom-window-test").toFile()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    @AfterTest
    fun cleanUp() {
        scope.cancel()
        dir.deleteTreeNoFollow()
    }

    private val status = object : Tool {
        override val spec = ToolSpec("device_status", "Battery and more", buildJsonObject { put("type", "object") })
        override val risk = Risk.Read
        override suspend fun run(args: JsonObject, ctx: ToolContext) = ToolResult("battery: 64%")
    }

    @Test
    fun aPhonePairsFromTheWindowAndShowsAsConnected() = runBlocking {
        val book = PhoneBook(File(dir, "pc/phones.json"))
        val hub = Hub(DesktopKey.load(File(dir, "pc")), book, "Desk", 0)
        try {
            val model = WindowModel(File(dir, "pc"), book, hub, scope)
            model.startPairing("127.0.0.1")
            val code = assertNotNull(PairingCode.parse(assertNotNull(model.state.value.pairingCode)))
            val phoneKey = DesktopKey.load(File(dir, "phone"))
            LinkDialer.pair(code, phoneKey, "Pixel", { listOf(status) }).close()
            val paired = withTimeout(10_000) { model.state.first { it.pairingCode == null && it.phones.isNotEmpty() } }
            assertEquals(listOf("Pixel"), paired.phones.map { it.name })
            assertEquals("Paired with Pixel.", paired.pairingNote)

            model.forget("Pixel")
            assertTrue(model.state.value.phones.isEmpty())
        } finally {
            hub.stop()
        }
    }

    @Test
    fun theSwitchesSaveWhatThePhoneMayUse() {
        val book = PhoneBook(File(dir, "pc/phones.json"))
        val hub = Hub(DesktopKey.load(File(dir, "pc")), book, "Desk", 0)
        try {
            val store = SharingStore(File(dir, "pc/sharing.json"))
            val model = WindowModel(File(dir, "pc"), book, hub, scope, store)
            assertEquals(Sharing(), model.state.value.sharing)
            model.setSharing(Sharing(files = true, changeFiles = true))
            assertEquals(Sharing(files = true, changeFiles = true), SharingStore(File(dir, "pc/sharing.json")).get())
            // Switching files off also stops saving files.
            model.setSharing(Sharing(files = false, changeFiles = true))
            assertEquals(Sharing(), model.state.value.sharing)
            assertEquals(Sharing(), store.get())
        } finally {
            hub.stop()
        }
    }

    @Test
    fun chatAnswersAndThePhonesQuestionWaitsForTheWindow() = runBlocking {
        val home = File(dir, "pc")
        val book = PhoneBook(File(home, "phones.json"))
        val hub = Hub(DesktopKey.load(home), book, "Desk", 0)
        try {
            val model = WindowModel(home, book, hub, scope) { _, _, _ ->
                WindowModel.Chat { text, ctx, onStep ->
                    onStep("device_status: battery: 64%")
                    if (ctx.confirm("Text Maya: running late?")) "Sent, and the battery is at 64% ($text)." else "Not sent."
                }
            }
            // Without an AI the window says what to do first, and sends nothing.
            model.send("hello")
            assertEquals(WindowModel.Who.Note, model.state.value.lines.single().who)

            assertEquals("Paste the key from your AI provider.", model.saveAi("deepseek", "", " "))
            assertNull(model.saveAi("deepseek", "", "sk-test"))
            assertEquals("deepseek", assertNotNull(DesktopAi.load(home)).provider)

            model.send("text Maya")
            val asked = withTimeout(10_000) { model.state.first { it.question != null } }
            assertEquals("Text Maya: running late?", asked.question!!.action)
            model.answer(true)
            val done = withTimeout(10_000) { model.state.first { !it.working && it.lines.lastOrNull()?.who == WindowModel.Who.Atom } }
            assertEquals(
                listOf(WindowModel.Who.Note, WindowModel.Who.You, WindowModel.Who.Step, WindowModel.Who.Atom),
                done.lines.map { it.who },
            )
            assertEquals("Sent, and the battery is at 64% (text Maya).", done.lines.last().text)
            assertNull(done.question)

            // The chat is kept: a window opened again shows it, and ATOM is reminded of the last turns.
            val again = WindowModel(home, book, hub, scope) { _, _, _ -> WindowModel.Chat { _, _, _ -> "ok" } }
            assertEquals(done.lines, again.state.value.lines)
            assertEquals(listOf(true to "text Maya", false to "Sent, and the battery is at 64% (text Maya)."), ChatLog.earlier(home))
            again.newChat()
            assertTrue(again.state.value.lines.isEmpty())
            assertTrue(ChatLog.load(home).isEmpty())
        } finally {
            hub.stop()
        }
    }

    @Test
    fun theWindowChatUsesThisComputersOwnToolsAndAsksInTheWindow() = runBlocking {
        val home = File(dir, "pc")
        val book = PhoneBook(File(home, "phones.json"))
        val hub = Hub(DesktopKey.load(home), book, "Desk", 0)
        val docs = File(dir, "Documents").apply { mkdirs() }
        File(docs, "plan.txt").writeText("ship 4.0.56")
        val own = ComputerTools({ Sharing(files = true, changeFiles = true, terminal = true) }, listOf(docs), { }, "Desk", local = true)
        try {
            val model = WindowModel(home, book, hub, scope, null, own::offered) { _, tools, _ ->
                WindowModel.Chat { _, ctx, onStep ->
                    val list = tools()
                    val read = list.first { it.spec.name == "computer_file_read" }
                    onStep(read.spec.name)
                    val text = read.run(kotlinx.serialization.json.buildJsonObject { put("path", "Documents/plan.txt") }, ctx).text
                    val run = list.first { it.spec.name == "computer_run" }
                    val asked = ctx.confirm(assertNotNull(run.approvalRequest(kotlinx.serialization.json.buildJsonObject { put("command", "ls") })).action)
                    "${list.map { it.spec.name }} $text asked=$asked " + read.spec.description.substringBefore(":")
                }
            }
            assertNull(model.saveAi("deepseek", "", "sk-test"))
            model.send("what is the plan?")
            val q = withTimeout(10_000) { model.state.first { it.question != null } }
            assertEquals("Run in the terminal: ls", q.question!!.action)
            model.answer(false)
            val done = withTimeout(10_000) { model.state.first { !it.working && it.lines.lastOrNull()?.who == WindowModel.Who.Atom } }
            val answer = done.lines.last().text
            assertTrue("ship 4.0.56 asked=false" in answer, answer)
            assertTrue("computer_files_list" in answer && "computer_run" in answer, answer)
            assertTrue(answer.endsWith("Read a file on this computer (Desk)"), answer)
        } finally {
            hub.stop()
        }
    }

    @Test
    fun theFirstRunStepsAreRememberedOnceDone() {
        val home = File(dir, "pc")
        val book = PhoneBook(File(home, "phones.json"))
        val hub = Hub(DesktopKey.load(home), book, "Desk", 0)
        try {
            val model = WindowModel(home, book, hub, scope)
            assertEquals(false, model.state.value.setupSeen)
            model.finishSetup()
            assertTrue(model.state.value.setupSeen)
            assertTrue(WindowModel(home, book, hub, scope).state.value.setupSeen)
        } finally {
            hub.stop()
        }
    }
}
