package atom.desktop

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
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.File
import java.net.InetSocketAddress
import java.nio.file.Files
import java.util.Collections
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** The window's newer places at work: tasks, past chats, the phone's memory, the phone's AI and offline AI. */
class WindowFeaturesTest {
    private val dir: File = Files.createTempDirectory("atom-features-test").toFile()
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

    private fun tool(name: String, risk: Risk = Risk.Read, body: (JsonObject) -> String) = object : Tool {
        override val spec = ToolSpec(name, name, buildJsonObject { put("type", "object") })
        override val risk = risk
        override suspend fun run(args: JsonObject, ctx: ToolContext) = ToolResult(body(args))
    }

    private fun model(
        name: String,
        localAi: LocalAi = LocalAi("http://127.0.0.1:1"),
        notify: (String, String) -> Unit = { _, _ -> },
        taskChat: ((DesktopAi, suspend () -> List<Tool>, String) -> WindowModel.Chat)? = null,
    ): Pair<WindowModel, Hub> {
        val home = File(dir, name).also { it.mkdirs() }
        val book = PhoneBook(File(home, "phones.json"))
        val hub = Hub(DesktopKey.load(home), book, "Desk", 0).also { hubs += it }
        val model = if (taskChat != null) {
            WindowModel(home, book, hub, scope, localAi = localAi, notify = notify, makeTaskChat = taskChat, makeChat = { _, _, _ -> WindowModel.Chat { t, _, _ -> "ok: $t" } })
        } else {
            WindowModel(home, book, hub, scope, localAi = localAi, notify = notify, makeChat = { _, _, _ -> WindowModel.Chat { t, _, _ -> "ok: $t" } })
        }
        return model to hub
    }

    /** Pairs a phone offering [tools] and keeps it connected; [onSetupAsk] is its answer to "Use the same AI as my phone". */
    private fun connect(model: WindowModel, hub: Hub, tools: List<Tool>, onSetupAsk: (suspend () -> String)? = null) = runBlocking {
        model.startPairing("127.0.0.1")
        val code = PairingCode.parse(model.state.value.pairingCode!!)!!
        val key = DesktopKey.load(File(dir, "phone-${hub.port}"))
        LinkDialer.pair(code, key, "Pixel 8", { tools }).close()
        withTimeout(10_000) { model.state.first { it.phones.isNotEmpty() && it.pairingCode == null } }
        links += LinkDialer.connect("127.0.0.1", hub.port, LinkedDevice("Desk", hub.fingerprint), key, "Pixel 8", { tools }, onSetupAsk = onSetupAsk)
        withTimeout(10_000) { model.state.first { it.connected.isNotEmpty() } }
    }

    private val memoryText = """
        MEMORY.md · 6 lines · 0 KiB · hash 1a2b3c4d
        Sections: Core memory (lines 1-3), Notes (lines 4-6)
        --- lines 1-6 ---
        # Core memory
        - Name: Sam

        # Notes
        - Prefers metric units
        - Sister: Maya
        (Only what was saved to memory is here.)
    """.trimIndent()

    @Test
    fun theMemoryPageReadsThePhonesMemoryAndForgetsOneLine() = runBlocking {
        val (model, hub) = model("memory")
        // No phone: memory is on the phone, so the page says to link one.
        model.loadMemory()
        assertEquals(WindowModel.MemoryProblem.NoPhone, withTimeout(10_000) { model.state.first { !it.memory.loading } }.memory.problem)

        val forgot = Collections.synchronizedList(mutableListOf<String>())
        val read = tool(PhoneMemory.READ) { memoryText }
        val forget = tool(PhoneMemory.FORGET, Risk.Sensitive) { a -> forgot += (a["text"] as JsonPrimitive).content; "Forgotten." }
        connect(model, hub, listOf(read, forget))
        model.loadMemory()
        val loaded = withTimeout(10_000) { model.state.first { !it.memory.loading && it.memory.items != null } }.memory
        assertEquals("Pixel 8", loaded.from)
        assertTrue(loaded.canForget)
        assertEquals(listOf("Name: Sam", "Prefers metric units", "Sister: Maya"), loaded.items!!.map { it.text })

        // The phone asks before forgetting; the window already asked, so the answer is yes.
        val maya = loaded.items!!.last()
        model.forgetMemory(maya)
        val after = withTimeout(10_000) { model.state.first { it.memory.note != null } }.memory
        assertEquals(listOf("- Sister: Maya"), forgot.toList())
        assertEquals("Forgotten: Sister: Maya", after.note)
        assertEquals(2, after.items!!.size)
    }

    @Test
    fun aPhoneThatDoesNotShareItsMemorySaysWhereToSwitchItOn() = runBlocking {
        val (model, hub) = model("not-shared")
        connect(model, hub, listOf(tool("device_status") { "battery: 64%" }))
        model.loadMemory()
        val m = withTimeout(10_000) { model.state.first { !it.memory.loading && it.memory.problem != null } }.memory
        assertEquals(WindowModel.MemoryProblem.NotShared, m.problem)
        assertEquals("Pixel 8", m.from)
    }

    @Test
    fun theSameAiAsThePhoneIsAskedForOnThePhoneAndAnOlderPhoneGetsTheSteps() = runBlocking {
        val (model, hub) = model("same-ai")
        var asked = 0
        connect(model, hub, emptyList()) { asked++; "The phone is asking." }
        model.askPhoneAi()
        val said = withTimeout(10_000) { model.state.first { it.aiAsk != null && !it.aiAsk!!.endsWith("…") } }.aiAsk!!
        assertEquals(1, asked)
        assertTrue(said.startsWith("Now tap Copy on your phone"), said)
        // The phone then sends the setup (after the tap there): it is used here and the line goes away.
        val setup = atom.linked.LinkSetup(chosen = atom.linked.SetupProvider("openai", "OpenAI", "OpenAiChat", "https://api.openai.com/v1", "openai", "gpt-4.1", "sk-test"))
        links.last().sendSetup(setup)
        val done = withTimeout(10_000) { model.state.first { it.ai != null } }
        assertEquals("openai", done.ai!!.provider)
        assertEquals(null, done.aiAsk)

        val (older, olderHub) = model("older-phone")
        connect(older, olderHub, emptyList())
        older.askPhoneAi()
        val steps = withTimeout(10_000) { older.state.first { it.aiAsk != null && !it.aiAsk!!.endsWith("…") } }.aiAsk!!
        assertTrue("Copy my AI setup" in steps, steps)
    }

    @Test
    fun aNewChatIsKeptAndCanBeOpenedAgain() = runBlocking {
        val (model, _) = model("chats")
        assertEquals(null, model.saveAi("deepseek", "", "sk-test"))
        model.send("How much battery?")
        withTimeout(10_000) { model.state.first { !it.working && it.lines.lastOrNull()?.who == WindowModel.Who.Atom } }
        model.newChat()
        val kept = model.state.value.pastChats.single()
        assertEquals("How much battery?", kept.title)
        assertTrue(model.state.value.lines.isEmpty())

        model.send("Find my big files")
        withTimeout(10_000) { model.state.first { !it.working && it.lines.lastOrNull()?.text == "ok: Find my big files" } }
        // Opening the kept one puts the open one in the list in its place.
        model.openChat(kept.id)
        assertEquals("ok: How much battery?", model.state.value.lines.last().text)
        assertEquals(listOf("Find my big files"), model.state.value.pastChats.map { it.title })
        model.deleteChat(model.state.value.pastChats.single().id)
        assertTrue(model.state.value.pastChats.isEmpty())
    }

    @Test
    fun aTaskRunsWithTheWindowsAiAndSaysSoInTheChatAndTheSystem() = runBlocking {
        val shown = Collections.synchronizedList(mutableListOf<Pair<String, String>>())
        val (model, _) = model("tasks", notify = { t, x -> shown += t to x }, taskChat = { _, _, _ -> WindowModel.Chat { text, _, _ -> "Done: $text" } })
        assertEquals(null, model.saveAi("deepseek", "", "sk-test"))
        val t = model.tasks.add("Weather", "Tell me the weather", "every 1h", reminder = false).getOrThrow()
        assertEquals(null, model.tasks.runNow(t.id))
        val s = withTimeout(10_000) {
            model.state.first { st -> st.tasks.singleOrNull()?.lastResult != null && st.lines.lastOrNull()?.text?.startsWith("Task") == true }
        }
        assertTrue(s.tasks.single().lastResult!!.startsWith("Done: This is the scheduled task \"Weather\""), s.tasks.single().lastResult)
        assertEquals("Weather", shown.single().first)
        assertTrue(s.lines.last().text.startsWith("Task \"Weather\" ran: Done:"), s.lines.last().text)

        val r = model.tasks.add("Water", "Drink water", "every 1h", reminder = true).getOrThrow()
        model.tasks.runNow(r.id)
        withTimeout(10_000) { model.state.first { it.lines.last().text == "Reminder: Drink water" } }
        assertEquals("Reminder" to "Drink water", shown.last())
    }

    /** A stand-in for Ollama: [models] with sizes; a pull sends [lines], one every [gapMs]. */
    private fun ollama(models: List<Pair<String, Long>>, lines: List<String>, gapMs: Long = 0, use: (LocalAi) -> Unit) {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.executor = java.util.concurrent.Executors.newCachedThreadPool { r -> Thread(r).apply { isDaemon = true } }
        val have = Collections.synchronizedList(models.toMutableList())
        server.createContext("/api/tags") { ex ->
            val body = """{"models":[${have.joinToString(",") { (n, size) -> "{\"name\":\"$n\",\"size\":$size}" }}]}""".toByteArray()
            ex.sendResponseHeaders(200, body.size.toLong())
            ex.responseBody.use { it.write(body) }
        }
        server.createContext("/api/pull") { ex ->
            val asked = String(ex.requestBody.readBytes())
            if (lines.any { "success" in it }) have += Regex("\"model\":\"([^\"]+)\"").find(asked)!!.groupValues[1] to 1_400_000_000L
            ex.sendResponseHeaders(200, 0)
            runCatching {
                ex.responseBody.use { out ->
                    lines.forEach { l ->
                        out.write((l + "\n").toByteArray())
                        out.flush()
                        if (gapMs > 0) Thread.sleep(gapMs)
                    }
                }
            }
        }
        server.start()
        try {
            use(LocalAi("http://127.0.0.1:${server.address.port}"))
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun anOfflineModelDownloadsWithProgressAndIsThenUsed() = ollama(
        listOf("qwen3:4b" to 2_500_000_000L),
        listOf(
            """{"status":"pulling manifest"}""",
            """{"status":"pulling","digest":"a","total":1400000000,"completed":700000000}""",
            """{"status":"pulling","digest":"b","total":500,"completed":500}""",
            """{"status":"success"}""",
        ),
    ) { ai ->
        runBlocking {
            val (model, _) = model("offline", localAi = ai)
            model.checkOffline()
            val checked = withTimeout(10_000) { model.state.first { it.local.checked } }.local
            assertTrue(checked.ollama)
            assertEquals(listOf(LocalAi.Installed("qwen3:4b", 2_500_000_000L)), checked.installed)

            model.useOfflineModel("qwen3:1.7b")
            val ready = withTimeout(10_000) { model.state.first { it.local.downloading == null && it.ai != null } }
            assertEquals("qwen3:1.7b", ready.ai!!.model)
            assertEquals(LocalAi.PROVIDER, ready.ai!!.provider)
            assertEquals(null, ready.local.note)
            assertEquals(null, ready.offline)
            // The small part that came after did not count as the model's size.
            assertEquals(1_400_000_000L, ready.local.total)
            assertTrue(ready.local.installed.any { it.name == "qwen3:1.7b" })
        }
    }

    @Test
    fun aDownloadCanBeStopped() = ollama(
        emptyList(),
        List(40) { """{"status":"pulling","digest":"a","total":5200000000,"completed":${it * 100_000_000L}}""" },
        gapMs = 150,
    ) { ai ->
        runBlocking {
            val (model, _) = model("stop", localAi = ai)
            model.useOfflineModel("qwen3:8b")
            withTimeout(10_000) { model.state.first { it.local.total > 0 } }
            model.stopOfflineDownload()
            val stopped = withTimeout(10_000) { model.state.first { it.local.downloading == null } }
            assertEquals(LocalAi.STOPPED, stopped.local.note)
            assertEquals(null, stopped.ai)
        }
    }

    @Test
    fun theOfflineChoiceFitsTheComputersMemory() {
        assertEquals("qwen3:1.7b", LocalAi.recommended(4).model)
        assertEquals("qwen3:4b", LocalAi.recommended(8).model)
        assertEquals("qwen3:4b", LocalAi.recommended(null).model)
        assertEquals("qwen3:8b", LocalAi.recommended(32).model)
        assertEquals("qwen3:1.7b", LocalAi.recommended(2).model)
        assertEquals("2.5 GB", LocalAi.size(2_500_000_000L))
        assertEquals("640 MB", LocalAi.size(640_000_000L))
        assertNotNull(LocalAi.CHOICES.firstOrNull { it.model == LocalAi.DEFAULT_MODEL })
    }
}
