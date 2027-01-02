package atom.desktop

import atom.core.io.deleteTreeNoFollow
import atom.core.llm.EngineCapabilities
import atom.core.llm.FinishReason
import atom.core.llm.LlmEngine
import atom.core.llm.LlmEvent
import atom.core.llm.LlmRequest
import atom.core.llm.Role
import atom.core.llm.ToolCall
import atom.core.llm.ToolSpec
import atom.core.tool.Risk
import atom.core.tool.Tool
import atom.core.tool.ToolContext
import atom.core.tool.ToolResult
import atom.linked.LinkDialer
import atom.linked.LinkedDevice
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.File
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class DesktopChatTest {
    private val dir: File = Files.createTempDirectory("atom-chat-test").toFile()

    @AfterTest
    fun cleanUp() {
        dir.deleteTreeNoFollow()
    }

    /** Answers with the given turns in order and keeps every request it got. */
    private class ScriptedEngine(private val turns: List<List<LlmEvent>>, vision: Boolean = false) : LlmEngine {
        val requests = CopyOnWriteArrayList<LlmRequest>()
        override val id = "scripted"
        override val capabilities = EngineCapabilities(nativeToolCalls = true, vision = vision, contextWindow = 32_000, onDevice = false)
        override fun stream(request: LlmRequest): Flow<LlmEvent> {
            requests += request
            return flowOf(*turns.getOrElse(requests.size - 1) { listOf(LlmEvent.TextDelta("No more."), LlmEvent.Finished(FinishReason.Stop)) }.toTypedArray())
        }
    }

    private val battery = object : Tool {
        override val spec = ToolSpec("device_status", "Battery and more", buildJsonObject { put("type", "object") })
        override val risk = Risk.Read
        override suspend fun run(args: JsonObject, ctx: ToolContext) = ToolResult("battery: 64% not charging")
    }

    @Test
    fun theComputersAiUsesThePhonesToolAndRemembersTheConversation() = runBlocking {
        val hub = Hub(DesktopKey.load(File(dir, "pc")), PhoneBook(File(dir, "pc/phones.json")), "Desk", 0)
        try {
            val phoneKey = DesktopKey.load(File(dir, "phone"))
            val (code, paired) = hub.openPairing("127.0.0.1")
            LinkDialer.pair(code, phoneKey, "Pixel", { listOf(battery) }).close()
            paired.await()
            LinkDialer.connect("127.0.0.1", hub.port, LinkedDevice("Desk", hub.fingerprint), phoneKey, "Pixel", { listOf(battery) })
            val peer = assertNotNull(hub.phone(timeoutMs = 5_000)).second
            val engine = ScriptedEngine(listOf(
                listOf(LlmEvent.ToolCallReady(ToolCall("c1", "device_status", "{}")), LlmEvent.Finished(FinishReason.ToolCalls)),
                listOf(LlmEvent.TextDelta("Your phone is at 64%."), LlmEvent.Finished(FinishReason.Stop)),
                listOf(LlmEvent.TextDelta("It was 64%."), LlmEvent.Finished(FinishReason.Stop)),
            ))
            val chat = DesktopChat(engine, "test-model", { peer.remoteTools("") }, "Pixel", "Desk")
            val ctx = object : ToolContext {
                override val taskId = "t"
                override suspend fun confirm(action: String) = false
            }
            val steps = mutableListOf<String>()
            val first = chat.send("How much battery does my phone have?", ctx, onStep = { steps += it })
            assertEquals("Your phone is at 64%.", first)
            assertEquals(listOf("device_status"), steps)
            // The phone's answer reached the AI as the tool's result.
            val toolTurn = engine.requests.flatMap { it.messages }.last { it.role == Role.Tool }
            assertTrue(toolTurn.toString().contains("64% not charging"), toolTurn.toString())
            // The phone's tools were offered.
            assertTrue("device_status" in engine.requests[0].tools.map { it.name })
            val second = chat.send("And before?", ctx)
            assertEquals("It was 64%.", second)
            assertTrue(engine.requests.last().messages.any { it.toString().contains("How much battery") }, "the second turn keeps the first")
        } finally {
            hub.stop()
        }
    }

    @Test
    fun theKeyIsNeverPrintedAndStaysInATOMsFolder() {
        val ai = DesktopAi("deepseek", "deepseek-chat", "sk-test-secret")
        DesktopAi.save(dir, ai)
        assertTrue("sk-test-secret" !in ai.toString())
        assertEquals(ai, DesktopAi.load(dir))
    }

    @Test
    fun withThePhonesMemoryOfferedThePromptSaysToLookThereFirst() {
        fun tool(name: String) = object : Tool {
            override val spec = ToolSpec(name, name, buildJsonObject { put("type", "object") })
            override val risk = Risk.Read
            override suspend fun run(args: JsonObject, ctx: ToolContext) = ToolResult("")
        }
        val ctx = object : ToolContext {
            override val taskId = "t"
            override suspend fun confirm(action: String) = false
        }
        fun systemOf(tools: List<Tool>): String {
            val engine = ScriptedEngine(listOf(listOf(LlmEvent.TextDelta("Ok."), LlmEvent.Finished(FinishReason.Stop))))
            runBlocking { DesktopChat(engine, "m", { tools }, "Pixel", "Desk").send("Where do I like to sit on planes?", ctx) }
            return engine.requests.single().messages.first { it.role == Role.System }.toString()
        }
        assertTrue(systemOf(listOf(battery, tool("memory_read"), tool("memory_append"))).contains("The user's memory is on the phone"))
        assertTrue(!systemOf(listOf(battery)).contains("The user's memory is on the phone"))
    }

    @Test
    fun anAttachedPictureReachesAnAiThatSeesAndStaysForTheNextQuestion() = runBlocking {
        val ctx = object : ToolContext {
            override val taskId = "t"
            override suspend fun confirm(action: String) = false
        }
        val picture = ChatFiles.pasted(java.awt.image.BufferedImage(20, 10, java.awt.image.BufferedImage.TYPE_INT_RGB), 1)
        val engine = ScriptedEngine(
            listOf(
                listOf(LlmEvent.TextDelta("A black box."), LlmEvent.Finished(FinishReason.Stop)),
                listOf(LlmEvent.TextDelta("Still black."), LlmEvent.Finished(FinishReason.Stop)),
            ),
            vision = true,
        )
        val chat = DesktopChat(engine, "m", { emptyList() }, "Pixel", "Desk")
        assertEquals("A black box.", chat.send("What is this?", ctx, files = listOf(picture)))
        val first = engine.requests[0].messages.last { it.role == Role.User }
        assertEquals(1, first.parts.count { it is atom.core.llm.ContentPart.Image })
        assertTrue(first.text.startsWith("What is this?"))
        chat.send("And now?", ctx)
        assertEquals(1, engine.requests[1].messages.sumOf { m -> m.parts.count { it is atom.core.llm.ContentPart.Image } })
    }
}
