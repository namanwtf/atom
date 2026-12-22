package atom.core

import atom.core.agent.Agent
import atom.core.agent.AgentConfig
import atom.core.agent.AgentEvent
import atom.core.agent.MadeUpData
import atom.core.agent.RepeatedLines
import atom.core.llm.ChatMessage
import atom.core.llm.FinishReason
import atom.core.llm.LlmEvent
import atom.core.tool.ToolRegistry
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** An answer that writes the same lines over and over is stopped there, and the run goes on as after any answer. */
class RepeatedLinesTest {
    private val start = "I will now check your recent notifications. Please wait while I gather the information.\n\n" +
        "*Fetching notifications...*\n\n*Notifications current:*\n\n"
    private val pair = "*09:00 - WhatsApp: \"Priya\" - \"I'm on my way\"*\n\n*09:00 - Telegram: \"Priya\" - \"I'm on my way\"*\n\n"

    @Test
    fun theLoopTheTestModelWroteIsStoppedAfterItsFirstRound() {
        val text = start + pair.repeat(8)
        val lines = RepeatedLines()
        assertTrue(lines.feed(text))
        assertEquals(start + pair, text.substring(0, lines.cutAt!!))
    }

    @Test
    fun aFewRepeatsAndShortLinesAreFine() {
        val song = "Happy birthday to you\nHappy birthday to you\nHappy birthday dear Sam\nHappy birthday to you\n"
        val list = (1..10).joinToString("") { "- Yes\n---\n" }
        val code = "```\n" + "println(\"hello world\")\n".repeat(8) + "```\n"
        val table = "| Day | Plan |\n" + "| Monday | Gym and work |\n".repeat(7)
        for (t in listOf(song, list, code, table, "Paris is the capital of France.")) {
            val lines = RepeatedLines()
            assertFalse(lines.feed(t), t)
            assertNull(lines.cutAt)
        }
    }

    @Test
    fun linesAreJudgedAsTheyArrive() {
        val lines = RepeatedLines()
        val text = StringBuilder()
        var at = -1
        for ((i, chunk) in (start + pair.repeat(8)).chunked(7).withIndex()) {
            text.append(chunk)
            if (lines.feed(text)) {
                at = i
                break
            }
        }
        assertTrue(at > 0)
        assertEquals((start + pair).length, lines.cutAt)
    }

    @Test
    fun theRunStopsTheLoopThenSendsTheMadeUpAnswerBack() = runTest {
        val looping = (start + pair.repeat(30)).chunked(20).map { LlmEvent.TextDelta(it) } + LlmEvent.Finished(FinishReason.Stop)
        val engine = ScriptedEngine(
            listOf(looping, listOf(LlmEvent.TextDelta("I could not read your notifications."), LlmEvent.Finished(FinishReason.Stop))),
        )
        val events = Agent(engine, ToolRegistry(listOf(EchoTool())), AgentConfig("m", "system"))
            .run(listOf(ChatMessage.user("What was my last notification about?")), FixedContext()).toList()
        // The looping answer was cut, then sent back once as made-up data.
        assertEquals(2, engine.requests.size)
        assertTrue(engine.requests[1].messages.any { "Never make data up" in it.text })
        val kept = engine.requests[1].messages.last { it.role == atom.core.llm.Role.Assistant }.text
        assertEquals((start + pair).trim(), kept.trim())
        assertEquals("I could not read your notifications.", events.filterIsInstance<AgentEvent.Done>().single().finalText)
        assertTrue(MadeUpData.suspect(kept))
    }
}
