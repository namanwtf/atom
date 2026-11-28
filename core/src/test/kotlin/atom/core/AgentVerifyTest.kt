package atom.core

import atom.core.agent.Agent
import atom.core.agent.AgentConfig
import atom.core.agent.AgentEvent
import atom.core.agent.RunControl
import atom.core.agent.TaskStatus
import atom.core.agent.VerifyPolicy
import atom.core.llm.ChatMessage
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
import atom.core.tool.ToolRegistry
import atom.core.tool.ToolResult
import atom.core.tool.schema
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Verify and recover at the run level: a run that wants to finish with a phone step unconfirmed is sent back once to
 * check and retry; what stays unconfirmed is said plainly; a run whose steps all checked out gets one short end check
 * against the final screen, which can only lower the verdict.
 */
class AgentVerifyTest {
    /** Plays [turns] in order: text, or a tool call written as "call:<name>". */
    private class Script(private val turns: List<String>) : LlmEngine {
        val requests = mutableListOf<LlmRequest>()
        override val id = "verify-test"
        override val capabilities = EngineCapabilities(nativeToolCalls = true, vision = false, contextWindow = 32_000, onDevice = false)

        override fun stream(request: LlmRequest): Flow<LlmEvent> = flow {
            requests += request
            val t = turns[minOf(requests.size - 1, turns.lastIndex)]
            if (t.startsWith("call:")) {
                emit(LlmEvent.ToolCallReady(ToolCall("c${requests.size}", t.removePrefix("call:"), "{}")))
                emit(LlmEvent.Finished(FinishReason.ToolCalls))
            } else {
                emit(LlmEvent.TextDelta(t))
                emit(LlmEvent.Finished(FinishReason.Stop))
            }
        }
    }

    /** A tap whose results come from [results] in order (the last one repeats). */
    private class Tap(private val results: List<ToolResult>) : Tool {
        var calls = 0
        override val spec = ToolSpec("tap", "Tap", schema())
        override val risk = Risk.Act
        override val usesPhoneUi = true
        override suspend fun run(args: JsonObject, ctx: ToolContext): ToolResult = results[minOf(calls++, results.lastIndex)]
    }

    private class Plain(name: String, private val text: String) : Tool {
        override val spec = ToolSpec(name, name, schema())
        override val risk = Risk.Read
        override suspend fun run(args: JsonObject, ctx: ToolContext) = ToolResult.ok(text)
    }

    private val ctx = object : ToolContext {
        override val taskId = "verify"
        override suspend fun confirm(action: String) = true
    }

    private val control = object : RunControl {
        var reads = 0
        override suspend fun finalState(): String {
            reads++
            return "app in front: com.android.settings\nNetwork & internet"
        }
    }

    private val missed = ToolResult.ok("Outcome: submitted, unconfirmed. Tapped n7 \"Network & internet\"; screen settled; foreground: com.android.settings.")
    private val landed = ToolResult.ok("Outcome: done. Tapped n7 \"Network & internet\"; screen settled; foreground: com.android.settings.")

    private fun agent(engine: LlmEngine, vararg tools: Tool, verify: VerifyPolicy = VerifyPolicy()) =
        Agent(engine, ToolRegistry(tools.toList()), AgentConfig(model = "m", systemPrompt = "sys", verify = verify))

    private val ask = listOf(ChatMessage.user("Open Settings and tap Network & internet."))

    @Test
    fun anUncheckedDoneIsSentBackOnceThenSaidPlainly() = runTest {
        val engine = Script(listOf("call:tap", "Done, it's open.", "Done, it's open."))
        val events = agent(engine, Tap(listOf(missed))).run(ask, ctx, control).toList()
        val done = assertIs<AgentEvent.Done>(events.last())

        // The second request carries the hidden first answer and the nudge naming the unconfirmed step.
        val nudge = engine.requests[2].messages.last()
        assertEquals(Role.User, nudge.role)
        assertTrue("Could not confirm: Tapped \"Network & internet\"" in nudge.text, nudge.text)
        val hidden = events.filterIsInstance<AgentEvent.Appended>().filter { it.message.role == Role.Assistant && it.message.toolCalls.isEmpty() }
        assertTrue(hidden.first().info.internal, "the premature answer is hidden from the user")
        assertFalse(hidden.last().info.internal)

        assertEquals(TaskStatus.NotVerified, done.verdict?.status)
        assertEquals("Done, it's open.\n\nCould not confirm: Tapped \"Network & internet\".", done.finalText)
        // No end check: the action checks already say not verified.
        assertEquals(3, engine.requests.size)
        assertEquals(0, control.reads)
    }

    @Test
    fun aRetryThatWorksEndsVerifiedAfterOneQuietEndCheck() = runTest {
        val engine = Script(listOf("call:tap", "Done.", "call:tap", "The Network & internet page is open.", "VERIFIED: Network & internet is on screen"))
        val tap = Tap(listOf(missed, landed))
        val events = agent(engine, tap).run(ask, ctx, control).toList()
        val done = assertIs<AgentEvent.Done>(events.last())

        assertEquals(2, tap.calls)
        assertEquals(TaskStatus.Verified, done.verdict?.status)
        assertEquals("Network & internet is on screen", done.verdict?.evidence)
        assertEquals("The Network & internet page is open.", done.finalText)
        // The end check went out with the run's tools and history and read the screen once; its reply never streamed.
        val check = engine.requests.last()
        assertEquals(listOf("tap"), check.tools.map { it.name })
        assertTrue("Request: Open Settings and tap Network & internet." in check.messages.last().text)
        assertTrue("app in front: com.android.settings" in check.messages.last().text)
        assertEquals(1, control.reads)
        assertFalse(events.filterIsInstance<AgentEvent.Text>().any { "VERIFIED" in it.delta })
    }

    @Test
    fun anEndCheckThatDisagreesSendsTheModelBackAndTheAnswerSaysSo() = runTest {
        val engine = Script(listOf("call:tap", "Done.", "NOT VERIFIED: the main Settings list is still showing", "Done."))
        val events = agent(engine, Tap(listOf(landed))).run(ask, ctx, control).toList()
        val done = assertIs<AgentEvent.Done>(events.last())
        assertEquals(TaskStatus.NotVerified, done.verdict?.status)
        assertEquals("Done.\n\nNot verified: the main Settings list is still showing.", done.finalText)
        // One end check only: no new action came after it.
        assertEquals(1, control.reads)
    }

    @Test
    fun anAnswerThatAlreadySaysItCouldNotConfirmIsKept() = runTest {
        val engine = Script(listOf("call:tap", "I tapped it but could not confirm it opened."))
        val events = agent(engine, Tap(listOf(missed)), verify = VerifyPolicy(maxNudges = 0)).run(ask, ctx, control).toList()
        val done = assertIs<AgentEvent.Done>(events.last())
        assertEquals("I tapped it but could not confirm it opened.", done.finalText)
        assertEquals(TaskStatus.NotVerified, done.verdict?.status)
    }

    @Test
    fun aRunThatDidNothingOnThePhoneIsUntouched() = runTest {
        val engine = Script(listOf("call:web_search", "Paris is the capital of France."))
        val events = agent(engine, Plain("web_search", "Paris")).run(listOf(ChatMessage.user("Capital of France?")), ctx, control).toList()
        val done = assertIs<AgentEvent.Done>(events.last())
        assertNull(done.verdict)
        assertEquals("Paris is the capital of France.", done.finalText)
        assertEquals(2, engine.requests.size)
        assertEquals(0, control.reads)
    }

    @Test
    fun switchedOffNothingIsChecked() = runTest {
        val engine = Script(listOf("call:tap", "Done."))
        val events = agent(engine, Tap(listOf(missed)), verify = VerifyPolicy(enabled = false)).run(ask, ctx, control).toList()
        val done = assertIs<AgentEvent.Done>(events.last())
        assertNull(done.verdict)
        assertEquals("Done.", done.finalText)
        assertEquals(2, engine.requests.size)
    }

    @Test
    fun theSameTapWithNoEffectThreeTimesEndsTheRunAndSaysSo() = runTest {
        val engine = Script(listOf("call:tap", "call:tap", "call:tap", "I tapped Network & internet three times; it did not open."))
        val tap = Tap(listOf(missed))
        val events = agent(engine, tap).run(ask, ctx, control).toList()
        val done = assertIs<AgentEvent.Done>(events.last())
        assertEquals(3, tap.calls)
        assertEquals(atom.core.agent.StopReason.Stuck, done.reason)
        assertEquals(TaskStatus.NotVerified, done.verdict?.status)
        assertTrue("Could not confirm: Tapped \"Network & internet\"" in done.finalText, done.finalText)
    }
}
