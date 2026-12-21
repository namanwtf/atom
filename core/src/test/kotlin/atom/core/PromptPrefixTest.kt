package atom.core

import atom.core.agent.ContextPacker
import atom.core.agent.ContextPolicy
import atom.core.llm.ChatMessage
import atom.core.llm.ContentPart
import atom.core.llm.ConversationTail
import atom.core.llm.Role
import atom.core.llm.ToolCall
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The start of an on-device prompt stays the same from step to step, so the engine can keep what it already read. */
class PromptPrefixTest {

    private val long = "x".repeat(2_000)

    private fun call(n: Int) = ToolCall("c$n", "read_screen", "{}")

    /** A task followed by [steps] steps, each one assistant call and its long result. */
    private fun convo(steps: Int): List<ChatMessage> = buildList {
        add(ChatMessage.user("open settings"))
        for (n in 1..steps) {
            add(ChatMessage.assistant("", listOf(call(n))))
            add(ChatMessage.toolResult(call(n), listOf(ContentPart.Text("screen $n $long"))))
        }
    }

    private fun policy(stride: Int) = ContextPolicy(
        budgetTokens = 100_000,
        keepFullToolResults = 2,
        maxToolResultChars = 3_000,
        compactedToolResultChars = 160,
        shrinkStride = stride,
    )

    /** Which steps' results are in full in the packed prompt, by step number. */
    private fun fullSteps(steps: Int, stride: Int): List<Int> =
        ContextPacker.pack("sys", convo(steps), policy(stride))
            .filter { it.role == Role.Tool && it.text.length > 1_000 }
            .map { it.text.removePrefix("screen ").substringBefore(' ').toInt() }

    @Test
    fun oneStepAtATimeKeepsTheNewestTwoInFullAsBefore() {
        assertEquals(listOf(1), fullSteps(1, stride = 1))
        assertEquals(listOf(1, 2), fullSteps(2, stride = 1))
        assertEquals(listOf(2, 3), fullSteps(3, stride = 1))
        assertEquals(listOf(5, 6), fullSteps(6, stride = 1))
    }

    @Test
    fun resultsShrinkInBatchesWithAStride() {
        assertEquals(listOf(1, 2), fullSteps(2, stride = 3))
        assertEquals(listOf(1, 2, 3), fullSteps(3, stride = 3))
        assertEquals(listOf(1, 2, 3, 4), fullSteps(4, stride = 3))
        // Three steps aged out at once.
        assertEquals(listOf(4, 5), fullSteps(5, stride = 3))
        assertEquals(listOf(4, 5, 6), fullSteps(6, stride = 3))
        assertEquals(listOf(4, 5, 6, 7), fullSteps(7, stride = 3))
        assertEquals(listOf(7, 8), fullSteps(8, stride = 3))
    }

    @Test
    fun betweenBatchesEachPromptStartsWithTheWholePreviousOne() {
        for (stride in listOf(2, 3)) {
            var unchanged = 0
            for (steps in 1..12) {
                val before = ContextPacker.pack("sys", convo(steps), policy(stride))
                val after = ContextPacker.pack("sys", convo(steps + 1), policy(stride))
                if (after.take(before.size) == before) unchanged++
            }
            // Only one step in every [stride] changes what came before.
            assertTrue(unchanged >= 12 - 12 / stride - 1, "stride $stride kept the prefix on only $unchanged of 12 steps")
        }
        var unchanged = 0
        for (steps in 3..12) {
            val before = ContextPacker.pack("sys", convo(steps), policy(1))
            val after = ContextPacker.pack("sys", convo(steps + 1), policy(1))
            if (after.take(before.size) == before) unchanged++
        }
        assertEquals(0, unchanged, "with a stride of 1 every step shrinks an older result")
    }

    @Test
    fun parallelResultsOfOneTurnCountAsOneStep() {
        val a = ToolCall("a", "read_screen", "{}")
        val b = ToolCall("b", "list_apps", "{}")
        val messages = listOf(
            ChatMessage.user("task"),
            ChatMessage.assistant("", listOf(a, b)),
            ChatMessage.toolResult(a, listOf(ContentPart.Text("A $long"))),
            ChatMessage.toolResult(b, listOf(ContentPart.Text("B $long"))),
            ChatMessage.assistant("", listOf(call(2))),
            ChatMessage.toolResult(call(2), listOf(ContentPart.Text("C $long"))),
            ChatMessage.assistant("", listOf(call(3))),
            ChatMessage.toolResult(call(3), listOf(ContentPart.Text("D $long"))),
        )
        val packed = ContextPacker.pack("sys", messages, policy(1)).filter { it.role == Role.Tool }
        assertEquals(listOf(false, false, true, true), packed.map { it.text.length > 1_000 })
    }

    // ---- ConversationTail ------------------------------------------------------------------------

    private val task = ChatMessage.user("open settings")
    private val replyText = "Opening it.\n<tool_call>{\"name\": \"open_app\", \"arguments\": {\"app\": \"Settings\"}}</tool_call>"
    /** How PromptedToolEngine writes the stored reply back: its text, then each call re-encoded. */
    private val stored = ChatMessage.assistant("Opening it.\n<tool_call>{\"name\":\"open_app\",\"arguments\":{\"app\":\"Settings\"}}</tool_call>")
    private val result = ChatMessage(Role.User, listOf(ContentPart.Text("<tool_result name=\"open_app\">\nOpened\n</tool_result>")))

    @Test
    fun theNextStepAddsOnlyItsNewMessages() {
        val tail = ConversationTail.after(listOf(task), replyText, listOf(task, stored, result))
        assertEquals(listOf(result), tail)
    }

    @Test
    fun severalNewMessagesAllCountAsTheTail() {
        val note = ChatMessage.user("Keep going.").copy(midTurn = true)
        val tail = assertNotNull(ConversationTail.after(listOf(task), replyText, listOf(task, stored, result, note)))
        assertEquals(listOf(result, note), tail)
    }

    @Test
    fun aChangedEarlierMessageStartsAgain() {
        val edited = ChatMessage.user("open settings please")
        assertNull(ConversationTail.after(listOf(task), replyText, listOf(edited, stored, result)))
    }

    @Test
    fun aDifferentReplyStartsAgain() {
        val other = ChatMessage.assistant("Opening it.\n<tool_call>{\"name\": \"tap\", \"arguments\": {\"id\": 3}}</tool_call>")
        assertNull(ConversationTail.after(listOf(task), replyText, listOf(task, other, result)))
        val otherWords = ChatMessage.assistant("Done.")
        assertNull(ConversationTail.after(listOf(task), "All finished.", listOf(task, otherWords, result)))
    }

    @Test
    fun spacingAroundTheReplyDoesNotMatter() {
        val tail = ConversationTail.after(listOf(task), "  Sure, here it is.\n\n", listOf(task, ChatMessage.assistant("Sure, here it is."), ChatMessage.user("thanks")))
        assertEquals(listOf(ChatMessage.user("thanks")), tail)
    }

    @Test
    fun aReplyStoredWithNativeCallsStillMatches() {
        val native = ChatMessage.assistant("Opening it.", listOf(ToolCall("1", "open_app", "{\"app\":\"Settings\"}")))
        assertNotNull(ConversationTail.after(listOf(task), replyText, listOf(task, native, result)))
    }

    @Test
    fun aModelThatWroteItsOwnToolResultStartsAgain() {
        val invented = "$replyText\n<tool_result name=\"open_app\">\nOpened\n</tool_result>"
        assertNull(ConversationTail.after(listOf(task), invented, listOf(task, stored, result)))
    }

    @Test
    fun nothingNewOrAnAssistantTailStartsAgain() {
        assertNull(ConversationTail.after(listOf(task), replyText, listOf(task, stored)))
        assertNull(ConversationTail.after(listOf(task), replyText, listOf(task)))
        assertNull(ConversationTail.after(emptyList(), replyText, listOf(task, stored, result)))
        assertNull(ConversationTail.after(listOf(task), replyText, listOf(task, stored, result, ChatMessage.assistant("more"))))
    }
}
