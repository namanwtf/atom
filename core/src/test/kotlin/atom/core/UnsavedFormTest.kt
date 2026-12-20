package atom.core

import atom.core.agent.Agent
import atom.core.agent.AgentConfig
import atom.core.agent.AgentEvent
import atom.core.agent.RunControl
import atom.core.agent.UnsavedForm
import atom.core.llm.ChatMessage
import atom.core.llm.EngineCapabilities
import atom.core.llm.FinishReason
import atom.core.llm.LlmEngine
import atom.core.llm.LlmEvent
import atom.core.llm.LlmRequest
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

/** A run that ends with typed text still in an open form is sent back once to save it. */
class UnsavedFormTest {
    // The Fossify Notes "Add a new note" dialog, as the look-only screen outline shows it.
    private val dialog = """
        app in front: org.fossify.notes
        - "Add a new note" (371,476)
        - Input "Groceries" hint="Label" (540,638) click long edit focused
        - "New note type:" (540,790)
        - Radio "Text note" (540,884) click checked
        - Radio "Checklist" (540,978) click unchecked
        - Button "Cancel" (600,1158) click
        - Button "OK" (842,1158) click
    """.trimIndent()

    @Test
    fun typedTextStillInAFormWithOkFindsTheButton() {
        assertEquals("OK", UnsavedForm.button(dialog, "Groceries"))
        // Case and a longer field text do not matter.
        assertEquals("OK", UnsavedForm.button(dialog, "groceries"))
    }

    @Test
    fun aHintOrAMissingFieldIsNotTypedText() {
        // "Label" is only the hint, and nothing holds "Milk".
        assertNull(UnsavedForm.button(dialog, "Label"))
        assertNull(UnsavedForm.button(dialog, "Milk"))
        // The text is in a field but nothing on screen saves it.
        assertNull(UnsavedForm.button(dialog.lines().filterNot { "OK" in it || "Cancel" in it }.joinToString("\n"), "Groceries"))
        // Text that is only shown (not in an editable field) does not count.
        assertNull(UnsavedForm.button("- \"Groceries\" (540,300)\n- Button \"Save\" (900,200) click", "Groceries"))
    }

    @Test
    fun aSaveIconAndATwoWordButtonCount() {
        val editor = "- Input \"Ravi\" hint=\"Name\" (540,500) click edit focused\n- IconButton desc=\"Save\" (1000,200) click"
        assertEquals("Save", UnsavedForm.button(editor, "Ravi"))
        val sheet = "- Input \"Passport\" (540,500) click edit\n- Button \"Add item\" (900,1200) click"
        assertEquals("Add item", UnsavedForm.button(sheet, "Passport"))
        // A disabled button, a Send button and a long title are not a save button.
        assertNull(UnsavedForm.button("- Input \"Hi\" (540,500) click edit\n- Button \"Save\" (900,200) click disabled", "Hi"))
        assertNull(UnsavedForm.button("- Input \"Hi\" (540,500) click edit\n- IconButton desc=\"Send\" (900,200) click", "Hi"))
        assertNull(UnsavedForm.button("- Input \"Hi\" (540,500) click edit\n- \"Add a new note\" (371,476) click", "Hi"))
    }

    @Test
    fun theTypedTextComesFromTheArguments() {
        assertEquals("Groceries", UnsavedForm.typed("""{"text": "Groceries", "id": "n2", "append": true}"""))
        assertNull(UnsavedForm.typed("""{"id": "n2"}"""))
        assertNull(UnsavedForm.typed("""{"text": "  "}"""))
        assertNull(UnsavedForm.typed("not json"))
        // A multi-line text is matched on its first line.
        assertEquals("OK", UnsavedForm.button(dialog, "Groceries\nmilk"))
    }

    /** Plays the turns in order: "call:<name> <json>" for a tool call, else text. */
    private class Script(private val turns: List<String>) : LlmEngine {
        val requests = mutableListOf<LlmRequest>()
        override val id = "form-test"
        override val capabilities = EngineCapabilities(nativeToolCalls = true, vision = false, contextWindow = 32_000, onDevice = false)

        override fun stream(request: LlmRequest): Flow<LlmEvent> = flow {
            requests += request
            val t = turns[minOf(requests.size - 1, turns.lastIndex)]
            if (t.startsWith("call:")) {
                val name = t.removePrefix("call:").substringBefore(' ')
                val args = t.substringAfter(' ', "{}")
                emit(LlmEvent.ToolCallReady(ToolCall("c${requests.size}", name, args)))
                emit(LlmEvent.Finished(FinishReason.ToolCalls))
            } else {
                emit(LlmEvent.TextDelta(t))
                emit(LlmEvent.Finished(FinishReason.Stop))
            }
        }
    }

    private class ScreenTool(name: String, private val reply: String) : Tool {
        var runs = 0
        override val spec = ToolSpec(name, name, schema())
        override val risk = Risk.Act
        override val usesPhoneUi = true
        override suspend fun run(args: JsonObject, ctx: ToolContext): ToolResult {
            runs++
            return ToolResult.ok(reply)
        }
    }

    private val ctx = object : ToolContext {
        override val taskId = "form"
        override suspend fun confirm(action: String) = true
    }

    private class Screen(var text: String) : RunControl {
        var reads = 0
        override suspend fun finalState(): String {
            reads++
            return text
        }
    }

    private val typedOk = "Outcome: done. Typed 9 chars into n2; screen settled; foreground: org.fossify.notes."
    private val tappedOk = "Outcome: done. Tapped n7 \"OK\"; screen settled; foreground: org.fossify.notes."

    private fun agent(engine: LlmEngine, vararg tools: Tool) =
        Agent(engine, ToolRegistry(tools.toList()), AgentConfig(model = "m", systemPrompt = "sys", maxSteps = 8))

    private val ask = listOf(ChatMessage.user("Make a note called Groceries in the Notes app."))

    @Test
    fun aRunThatEndsWithTheFormUnsavedIsSentBackOnce() = runTest {
        val engine = Script(
            listOf(
                """call:type_text {"text": "Groceries", "id": "n2"}""",
                "The note Groceries was created.",
                """call:tap {"id": "n7"}""",
                "The note Groceries was created.",
                "VERIFIED: the note is open",
            ),
        )
        val tap = ScreenTool("tap", tappedOk)
        val screen = Screen(dialog)
        val events = agent(engine, ScreenTool("type_text", typedOk), tap).run(ask, ctx, screen).toList()

        assertEquals(1, tap.runs, "the model was sent back and tapped OK")
        val nudge = engine.requests[2].messages.last().text
        assertTrue("You typed \"Groceries\"" in nudge && "\"OK\" button not tapped" in nudge, nudge)
        val done = assertIs<AgentEvent.Done>(events.last())
        assertEquals("The note Groceries was created.", done.finalText)
        // The hidden first answer never reached the user.
        val shown = events.filterIsInstance<AgentEvent.Appended>().filter { !it.info.internal }.map { it.message.text }
        assertEquals(1, shown.count { it == "The note Groceries was created." })
    }

    @Test
    fun aTapAfterTypingOrASavedFormIsLeftAlone() = runTest {
        // Typed, then tapped OK: the last phone action is not typing, so the screen is not even looked at for it.
        val engine = Script(listOf("""call:type_text {"text": "Groceries"}""", """call:tap {"id": "n7"}""", "Created.", "VERIFIED: ok"))
        val screen = Screen(dialog)
        agent(engine, ScreenTool("type_text", typedOk), ScreenTool("tap", tappedOk)).run(ask, ctx, screen).toList()
        assertFalse(engine.requests.any { r -> r.messages.any { "You typed" in it.text } })

        // Typed, and the form is gone from the screen (the app saved it itself): no nudge.
        val engine2 = Script(listOf("""call:type_text {"text": "Groceries"}""", "Created.", "VERIFIED: ok"))
        val saved = Screen("app in front: org.fossify.notes\n- \"Groceries\" (540,300)")
        agent(engine2, ScreenTool("type_text", typedOk)).run(ask, ctx, saved).toList()
        assertFalse(engine2.requests.any { r -> r.messages.any { "You typed" in it.text } })
    }

    @Test
    fun theModelIsSentBackAtMostOnce() = runTest {
        val engine = Script(listOf("""call:type_text {"text": "Groceries"}""", "Created.", "Created.", "Created.", "Created."))
        agent(engine, ScreenTool("type_text", typedOk)).run(ask, ctx, Screen(dialog)).toList()
        assertEquals(1, engine.requests.flatMap { it.messages }.distinct().count { "You typed" in it.text })
    }
}
