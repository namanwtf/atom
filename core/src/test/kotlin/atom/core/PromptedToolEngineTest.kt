package atom.core

import atom.core.agent.ContextPacker
import atom.core.agent.ContextPolicy
import atom.core.llm.ChatMessage
import atom.core.llm.ContentPart
import atom.core.llm.FinishReason
import atom.core.llm.LlmEvent
import atom.core.llm.LlmRequest
import atom.core.llm.PromptedToolEngine
import atom.core.llm.Role
import atom.core.llm.ToolCall
import atom.core.tool.schema
import atom.core.llm.ToolSpec
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class PromptedToolEngineTest {
    private val tools = listOf(ToolSpec("tap", "Tap", schema { string("id", "node id") }))

    private fun chunked(vararg chunks: String) = ScriptedEngine(
        listOf(chunks.map { LlmEvent.TextDelta(it) } + LlmEvent.Finished(FinishReason.Stop)),
    )

    @Test
    fun parsesCallSplitAcrossChunksAndHidesTag() = runTest {
        val inner = chunked("Opening it. <tool", "_call>{\"name\":\"tap\",", "\"arguments\":{\"id\":\"7\"}}</tool_", "call>")
        val events = PromptedToolEngine(inner).stream(LlmRequest("m", listOf(ChatMessage.user("x")), tools)).toList()

        val text = events.filterIsInstance<LlmEvent.TextDelta>().joinToString("") { it.text }
        assertEquals("Opening it. ", text)
        val call = events.filterIsInstance<LlmEvent.ToolCallReady>().single().call
        assertEquals("tap", call.name)
        assertEquals("""{"id":"7"}""", call.argumentsJson)
        assertEquals(FinishReason.ToolCalls, (events.last() as LlmEvent.Finished).reason)
    }

    @Test
    fun acceptsMissingClosingTag() = runTest {
        val inner = chunked("<tool_call>{\"name\":\"tap\",\"arguments\":{}}")
        val events = PromptedToolEngine(inner).stream(LlmRequest("m", listOf(ChatMessage.user("x")), tools)).toList()
        assertEquals(1, events.filterIsInstance<LlmEvent.ToolCallReady>().size)
    }

    @Test
    fun plainLessThanIsNotSwallowed() = runTest {
        val inner = chunked("a < b and <to", "day")
        val events = PromptedToolEngine(inner).stream(LlmRequest("m", listOf(ChatMessage.user("x")), tools)).toList()
        assertEquals("a < b and <today", events.filterIsInstance<LlmEvent.TextDelta>().joinToString("") { it.text })
    }

    @Test
    fun stopsWhenTheModelInventsTheToolResult() = runTest {
        // What Qwen3 0.6B wrote on the runner: a call, then a made-up result for it.
        val inner = chunked(
            "\n\n", "<tool_call>{\"name\": \"tap\", \"arguments\": {\"id\": \"3\"}}</tool_call>", "\n", "<tool_result", ">",
            "\n1. Quantum chip", " announced", "\n</tool_result>",
        )
        val events = PromptedToolEngine(inner).stream(LlmRequest("m", listOf(ChatMessage.user("x")), tools)).toList()
        val text = events.filterIsInstance<LlmEvent.TextDelta>().joinToString("") { it.text }
        assertTrue("tool_result" !in text && "Quantum" !in text, text)
        assertEquals("tap", events.filterIsInstance<LlmEvent.ToolCallReady>().single().call.name)
        assertEquals(FinishReason.ToolCalls, (events.last() as LlmEvent.Finished).reason)
    }

    @Test
    fun aCallInTheNoToolsWrapUpNeverShowsAsText() = runTest {
        // The step-limit wrap-up offers no tools; a small model writes a call anyway.
        val inner = chunked("I opened the page but ran out of steps. ", "<tool_call>{\"name\": \"tap\", ", "\"arguments\": {}}</tool", "_call>", " Sorry.")
        val events = PromptedToolEngine(inner).stream(LlmRequest("m", listOf(ChatMessage.user("x")))).toList()
        val text = events.filterIsInstance<LlmEvent.TextDelta>().joinToString("") { it.text }
        assertEquals("I opened the page but ran out of steps.  Sorry.", text)
        assertTrue(events.none { it is LlmEvent.ToolCallReady })
        assertEquals(FinishReason.Stop, (events.last() as LlmEvent.Finished).reason)
    }

    @Test
    fun aToolResultTagBeforeAnyCallIsKept() = runTest {
        val inner = chunked("Atom sends results in <tool_result> blocks.")
        val events = PromptedToolEngine(inner).stream(LlmRequest("m", listOf(ChatMessage.user("x")), tools)).toList()
        assertEquals("Atom sends results in <tool_result> blocks.", events.filterIsInstance<LlmEvent.TextDelta>().joinToString("") { it.text })
    }

    @Test
    fun rewritesHistoryIntoPlainMessages() = runTest {
        val inner = chunked("ok")
        val call = ToolCall("c1", "tap", """{"id":"1"}""")
        val history = listOf(
            ChatMessage.system("sys"),
            ChatMessage.user("go"),
            ChatMessage.assistant("", listOf(call)),
            ChatMessage.toolResult(call, listOf(ContentPart.Text("tapped"))),
        )
        PromptedToolEngine(inner).stream(LlmRequest("m", history, tools)).toList()
        val sent = inner.requests.single()
        assertTrue(sent.tools.isEmpty())
        assertTrue(sent.messages.first().text.contains("## tap"))
        assertTrue(sent.messages[2].text.contains("<tool_call>"))
        assertEquals(Role.User, sent.messages[3].role)
    }

    private val enable = ToolSpec("enable_tools", "Load a group", schema { string("groups", "names") })
    private val send = ToolSpec("send_message", "Send a text", schema { string("to", "who") })

    @Test
    fun aToolLoadedLaterLeavesTheStartOfThePromptAsItWas() = runTest {
        // An on-device engine reuses its cache for the longest common prefix: the system prompt and the turns before
        // a tool group was loaded must read the same in every later request, follow-ups included.
        val inner = ScriptedEngine(listOf(listOf(LlmEvent.TextDelta("ok"), LlmEvent.Finished(FinishReason.Stop))))
        val engine = PromptedToolEngine(inner)
        val call = ToolCall("c1", "enable_tools", """{"groups":"messages"}""")
        val turn1 = listOf(ChatMessage.system("sys"), ChatMessage.user("text Ravi"))
        engine.stream(LlmRequest("m", turn1, tools + enable)).toList()
        val turn2 = turn1 + ChatMessage.assistant("", listOf(call)) + ChatMessage.toolResult(call, listOf(ContentPart.Text("Loaded.")))
        engine.stream(LlmRequest("m", turn2, tools + enable + send)).toList()
        val turn3 = turn2 + ChatMessage.assistant("Sent.") + ChatMessage.user("thanks")
        engine.stream(LlmRequest("m", turn3, tools + enable + send)).toList()

        val (r1, r2, r3) = inner.requests.map { it.messages }
        assertEquals(r1[0], r2[0], "the system prompt with its tool list is unchanged")
        assertTrue("## send_message" !in r2[0].text)
        assertEquals(r1, r2.take(r1.size), "the first turn reads the same")
        assertTrue(r2.last().text.startsWith("<tool_result"))
        assertTrue("# More tools, loaded now" in r2.last().text && "## send_message" in r2.last().text)
        assertEquals(r2, r3.take(r2.size), "the follow-up keeps every earlier message as it was sent")
        assertTrue("## send_message" !in r3.last().text)
    }

    @Test
    fun aNewConversationOrSystemPromptStartsTheToolListAgain() = runTest {
        val inner = ScriptedEngine(listOf(listOf(LlmEvent.TextDelta("ok"), LlmEvent.Finished(FinishReason.Stop))))
        val engine = PromptedToolEngine(inner)
        engine.stream(LlmRequest("m", listOf(ChatMessage.system("sys"), ChatMessage.user("a")), tools)).toList()
        engine.stream(LlmRequest("m", listOf(ChatMessage.system("sys"), ChatMessage.user("a"), ChatMessage.assistant("b"), ChatMessage.user("c")), tools + send)).toList()
        engine.stream(LlmRequest("m", listOf(ChatMessage.system("other day"), ChatMessage.user("x")), tools + send)).toList()
        engine.stream(LlmRequest("m", listOf(ChatMessage.system("other day"), ChatMessage.user("y")), tools)).toList()

        val sent = inner.requests.map { it.messages }
        assertTrue("## send_message" in sent[1].last().text)
        // A new system prompt: every tool goes back into it.
        assertTrue("## send_message" in sent[2].first().text && "## tap" in sent[2].first().text)
        assertEquals("x", sent[2].last().text)
        // A tool no longer offered is no longer described.
        assertTrue("## send_message" !in sent[3].first().text && "## send_message" !in sent[3].last().text)
    }

    @Test
    fun requestWithoutToolsStillWritesOutEarlierCalls() = runTest {
        val inner = chunked("Done for now.")
        val call = ToolCall("c1", "tap", """{"id":"1"}""")
        val history = listOf(
            ChatMessage.system("sys"),
            ChatMessage.user("go"),
            ChatMessage.assistant("", listOf(call)),
            ChatMessage.toolResult(call, listOf(ContentPart.Text("tapped"))),
            ChatMessage.user("wrap up"),
        )
        val events = PromptedToolEngine(inner).stream(LlmRequest("m", history)).toList()
        val sent = inner.requests.single()
        assertEquals("sys", sent.messages.first().text, "no tool instructions without tools")
        assertTrue(sent.messages[2].text.contains("<tool_call>"))
        assertTrue(sent.messages[2].toolCalls.isEmpty())
        assertEquals(Role.User, sent.messages[3].role)
        assertTrue(sent.messages[3].text.contains("<tool_result name=\"tap\">"))
        assertEquals("Done for now.", events.filterIsInstance<LlmEvent.TextDelta>().joinToString("") { it.text })
    }
}

class ContextPackerTest {
    @Test
    fun keepsTaskAndRecentStepsWithinBudget() {
        val convo = buildList {
            add(ChatMessage.user("the task"))
            repeat(40) { i ->
                val call = ToolCall("c$i", "read_screen", "{}")
                add(ChatMessage.assistant("", listOf(call)))
                add(ChatMessage.toolResult(call, listOf(ContentPart.Text("x".repeat(4000)))))
            }
        }
        val packed = ContextPacker.pack("sys", convo, ContextPolicy(budgetTokens = 3000))

        assertEquals("the task", packed[1].text)
        assertTrue(packed.sumOf(ContextPacker::estimate) <= 3200)
        // Tool results never lose their tool call.
        packed.forEachIndexed { i, m -> if (m.role == Role.Tool) assertTrue(packed[i - 1].role in setOf(Role.Assistant, Role.Tool)) }
    }

    @Test
    fun onlyNewestScreenshotSurvives() {
        val img = ContentPart.Image("image/png", "AAAA")
        val convo = listOf(
            ChatMessage.user("task"),
            ChatMessage(Role.User, listOf(img)),
            ChatMessage(Role.User, listOf(img)),
        )
        val packed = ContextPacker.pack("sys", convo, ContextPolicy())
        assertEquals(1, packed.count { m -> m.parts.any { it is ContentPart.Image } })
    }
}
