package atom.core

import atom.core.agent.Agent
import atom.core.agent.AgentConfig
import atom.core.agent.AgentEvent
import atom.core.agent.RunControl
import atom.core.agent.StopReason
import atom.core.llm.ChatMessage
import atom.core.llm.EngineCapabilities
import atom.core.llm.FinishReason
import atom.core.llm.LlmEngine
import atom.core.llm.LlmEvent
import atom.core.llm.LlmRequest
import atom.core.llm.ReasoningEffort
import atom.core.llm.Role
import atom.core.llm.ToolCall
import atom.core.tool.ToolRegistry
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * A run must end with words for the user. On a real phone DeepSeek Flash with Deep Think ended runs of 12, 65 and 36
 * steps with no answer at all: its last turn had only reasoning (the reply sat in reasoning_content, content empty).
 */
class AgentFinalAnswerTest {
    private fun config() = AgentConfig(
        model = "m",
        systemPrompt = "sys",
        maxSteps = 6,
        reasoning = ReasoningEffort.High,
        briefReasoning = ReasoningEffort.Off,
    )

    private fun call(text: String, id: String = "c-$text") =
        listOf(LlmEvent.ToolCallReady(ToolCall(id, "echo", """{"text":"$text"}""")), LlmEvent.Finished(FinishReason.ToolCalls))

    private val thoughtOnly = listOf(LlmEvent.ReasoningDelta("The launcher is a system app, so this can't be changed."), LlmEvent.Finished(FinishReason.Stop))

    private suspend fun run(engine: LlmEngine, config: AgentConfig = config()): List<AgentEvent> =
        Agent(engine, ToolRegistry(listOf(EchoTool())), config).run(listOf(ChatMessage.user("change the launcher")), FixedContext()).toList()

    @Test
    fun aLastTurnWithOnlyThinkingIsAskedOnceForTheAnswer() = runTest {
        val engine = ScriptedEngine(
            listOf(
                call("look"),
                thoughtOnly,
                listOf(LlmEvent.TextDelta("I can't change the HONOR launcher: it is a system app."), LlmEvent.Finished(FinishReason.Stop)),
            ),
        )
        val events = run(engine)
        val done = assertIs<AgentEvent.Done>(events.last())
        assertEquals(StopReason.Completed, done.reason)
        assertEquals("I can't change the HONOR launcher: it is a system app.", done.finalText)
        assertEquals(3, engine.requests.size)

        val ask = engine.requests[2]
        assertTrue(ask.tools.isEmpty(), "no tools: the model can only answer")
        assertEquals(ReasoningEffort.Off, ask.reasoning)
        assertEquals(Agent.FINAL_ANSWER, ask.messages.last().text)
        assertTrue(ask.messages.last().midTurn)

        // The thinking stays with its turn, the nudge is internal, the answer is the last message.
        val appended = events.filterIsInstance<AgentEvent.Appended>()
        assertTrue(appended.single { it.message.text == Agent.FINAL_ANSWER }.info.internal)
        val last = done.newMessages.last()
        assertEquals(Role.Assistant, last.role)
        assertEquals("I can't change the HONOR launcher: it is a system app.", last.text)
        assertTrue(last.toolCalls.isEmpty())
    }

    @Test
    fun anEmptyLastTurnIsAskedToo() = runTest {
        val engine = ScriptedEngine(
            listOf(
                listOf(LlmEvent.Finished(FinishReason.Stop)),
                listOf(LlmEvent.TextDelta("Nothing to do here."), LlmEvent.Finished(FinishReason.Stop)),
            ),
        )
        val done = assertIs<AgentEvent.Done>(run(engine).last())
        assertEquals("Nothing to do here.", done.finalText)
        assertEquals(2, engine.requests.size)
    }

    @Test
    fun theAskHappensOnlyOnceAndLeavesNoTraceWhenItGetsNothing() = runTest {
        val engine = ScriptedEngine(listOf(thoughtOnly))
        val done = assertIs<AgentEvent.Done>(run(engine).last())
        assertEquals(StopReason.Completed, done.reason)
        assertEquals("", done.finalText)
        assertEquals(2, engine.requests.size)
        assertTrue(done.newMessages.none { it.text == Agent.FINAL_ANSWER })
    }

    @Test
    fun theAskHappensAtMostOncePerRunEvenAfterAMessageSentToTheRun() = runTest {
        val engine = ScriptedEngine(
            listOf(
                thoughtOnly,
                listOf(LlmEvent.TextDelta("first"), LlmEvent.Finished(FinishReason.Stop)),
                thoughtOnly,
                listOf(LlmEvent.TextDelta("second"), LlmEvent.Finished(FinishReason.Stop)),
            ),
        )
        var sent = false
        // A message reaches the run right after the first answer, so the model gets another turn.
        val control = object : RunControl {
            override fun drainSteering(): List<ChatMessage> =
                if (!sent && engine.requests.size == 2) {
                    sent = true
                    listOf(ChatMessage.user("and be careful"))
                } else {
                    emptyList()
                }
        }
        val events = Agent(engine, ToolRegistry(listOf(EchoTool())), config())
            .run(listOf(ChatMessage.user("change the launcher")), FixedContext(), control).toList()
        val done = assertIs<AgentEvent.Done>(events.last())
        assertTrue(sent)
        assertEquals("", done.finalText)
        assertEquals(3, engine.requests.size, "no second final-answer request")
        assertEquals(1, engine.requests.count { r -> r.messages.lastOrNull()?.text == Agent.FINAL_ANSWER })
    }

    @Test
    fun aRunWithAnAnswerIsNotAskedAgain() = runTest {
        val engine = ScriptedEngine(listOf(listOf(LlmEvent.TextDelta("Done."), LlmEvent.Finished(FinishReason.Stop))))
        assertEquals("Done.", assertIs<AgentEvent.Done>(run(engine).last()).finalText)
        assertEquals(1, engine.requests.size)
    }

    @Test
    fun askingCanBeTurnedOff() = runTest {
        val engine = ScriptedEngine(listOf(thoughtOnly))
        val done = assertIs<AgentEvent.Done>(run(engine, config().copy(askForAnswer = false)).last())
        assertEquals("", done.finalText)
        assertEquals(1, engine.requests.size)
    }

    /** Calls echo with a new text each step while tools are offered, so the loop guard never steps in. */
    private class ExploringEngine : LlmEngine {
        val requests = mutableListOf<LlmRequest>()
        override val id = "exploring"
        override val capabilities = EngineCapabilities(nativeToolCalls = true, vision = false, contextWindow = 32_000, onDevice = false)

        override fun stream(request: LlmRequest): Flow<LlmEvent> = flow {
            requests += request
            if (request.tools.isEmpty()) {
                emit(LlmEvent.TextDelta("wrapped"))
                emit(LlmEvent.Finished(FinishReason.Stop))
                return@flow
            }
            val n = requests.size
            emit(LlmEvent.ToolCallReady(ToolCall("c$n", "echo", """{"text":"step $n"}""")))
            emit(LlmEvent.Finished(FinishReason.ToolCalls))
        }
    }

    @Test
    fun aLongRunGetsACheckInEveryFewSteps() = runTest {
        val engine = ExploringEngine()
        val events = run(engine, config().copy(maxSteps = 7, checkInEvery = 3))
        val checkIns = events.filterIsInstance<AgentEvent.Appended>().filter { it.message.text.endsWith(Agent.CHECK_IN) }
        // After steps 3 and 6; none after the last step, where the wrap-up takes over.
        assertEquals(listOf(Agent.checkIn(3), Agent.checkIn(6)), checkIns.map { it.message.text })
        assertTrue(checkIns.all { it.info.internal && it.message.midTurn })
        // The model sees it on the next request.
        assertEquals(Agent.checkIn(3), engine.requests[3].messages.last().text)
        assertTrue("can't be done on this phone" in Agent.CHECK_IN)
        assertEquals(StopReason.StepLimit, assertIs<AgentEvent.Done>(events.last()).reason)
    }

    @Test
    fun aModelThatStopsAfterTheCheckInEndsTheRunWithItsAnswer() = runTest {
        val engine = ScriptedEngine(
            listOf(
                call("a"),
                call("b"),
                listOf(LlmEvent.TextDelta("This can't be done: the launcher is a system app."), LlmEvent.Finished(FinishReason.Stop)),
            ),
        )
        val done = assertIs<AgentEvent.Done>(run(engine, config().copy(checkInEvery = 2)).last())
        assertEquals(StopReason.Completed, done.reason)
        assertEquals(Agent.checkIn(2), engine.requests[2].messages.last().text)
        assertEquals("This can't be done: the launcher is a system app.", done.finalText)
    }

    @Test
    fun noCheckInByDefault() = runTest {
        val engine = ExploringEngine()
        val events = run(engine, config().copy(maxSteps = 7))
        assertFalse(events.filterIsInstance<AgentEvent.Appended>().any { it.message.text.endsWith(Agent.CHECK_IN) })
    }
}
