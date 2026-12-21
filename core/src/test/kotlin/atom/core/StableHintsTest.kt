package atom.core

import atom.core.agent.StableHints
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** A follow-up keeps its conversation's system prompt when a task only added to memory; removals always reach it. */
class StableHintsTest {

    private var clock = 0L
    private val hints = StableHints(keepMs = 1_000, maxConversations = 2, now = { clock })

    private val memory = "## Long-term memory\n<memory section=\"Core memory\">\n- Name: Asha\n</memory>"
    private val memoryPlusLine = "## Long-term memory\n<memory section=\"Core memory\">\n- Name: Asha\n- Report written\n</memory>"
    private val memoryCleared = "## Long-term memory\n<memory section=\"Core memory\">\n</memory>"
    private val memoryEdited = "## Long-term memory\n<memory section=\"Core memory\">\n- Name: Asha K\n</memory>"
    private val skills = "## Skills\n- trip-planner"

    private fun notes(mem: String, sk: String = skills) = listOf("extend.memory" to mem, "extend.skills" to sk)

    @Test
    fun aLineTheTaskSavedKeepsTheEarlierNotesForTheFollowUp() {
        assertEquals(notes(memory), hints.forRun("c1", notes(memory)))
        clock += 500
        assertEquals(notes(memory), hints.forRun("c1", notes(memoryPlusLine)))
    }

    @Test
    fun aClearedOrEditedMemoryIsTakenFreshAtOnce() {
        hints.forRun("c1", notes(memory))
        assertEquals(notes(memoryCleared), hints.forRun("c1", notes(memoryCleared)))
        hints.forRun("c2", notes(memory))
        assertEquals(notes(memoryEdited), hints.forRun("c2", notes(memoryEdited)))
    }

    @Test
    fun aSkillSwitchedOffIsTakenFreshWhileTheMemoryNoteStaysAsItWas() {
        hints.forRun("c1", notes(memory))
        val fresh = notes(memoryPlusLine, sk = "## Skills")
        assertEquals(listOf("extend.memory" to memory, "extend.skills" to "## Skills"), hints.forRun("c1", fresh))
    }

    @Test
    fun aNewConversationReadsTheNotesFresh() {
        hints.forRun("c1", notes(memory))
        assertEquals(notes(memoryPlusLine), hints.forRun("c2", notes(memoryPlusLine)))
    }

    @Test
    fun aConversationPickedUpLaterReadsTheNotesFresh() {
        hints.forRun("c1", notes(memory))
        clock += 1_001
        assertEquals(notes(memoryPlusLine), hints.forRun("c1", notes(memoryPlusLine)))
    }

    @Test
    fun eachFollowUpCountsFromTheLastRunAndKeepsTheFirstNotes() {
        hints.forRun("c1", notes(memory))
        clock += 900
        hints.forRun("c1", notes(memoryPlusLine))
        clock += 900
        assertEquals(notes(memory), hints.forRun("c1", notes("$memoryPlusLine\n- Another line")))
    }

    @Test
    fun aChangedSetOfNotesIsTakenFresh() {
        hints.forRun("c1", notes(memory))
        val more = notes(memoryPlusLine) + ("engram" to "## Engram")
        assertEquals(more, hints.forRun("c1", more))
    }

    @Test
    fun theOldestConversationIsDroppedPastTheLimit() {
        hints.forRun("c1", notes(memory))
        hints.forRun("c2", notes(memory))
        hints.forRun("c3", notes(memory))
        assertEquals(notes(memoryPlusLine), hints.forRun("c1", notes(memoryPlusLine)))
    }

    @Test
    fun forgetMakesTheNextRunReadFresh() {
        hints.forRun("c1", notes(memory))
        hints.forget("c1")
        assertEquals(notes(memoryPlusLine), hints.forRun("c1", notes(memoryPlusLine)))
    }

    @Test
    fun onlyAddedNeedsEveryEarlierLineInOrder() {
        assertTrue(StableHints.onlyAdded("a\nb", "a\nb"))
        assertTrue(StableHints.onlyAdded("a\nb", "a\nx\nb\ny"))
        assertFalse(StableHints.onlyAdded("a\nb", "b\na"))
        assertFalse(StableHints.onlyAdded("a\nb", "a"))
        assertFalse(StableHints.onlyAdded("a\nb", "a\nB"))
    }
}
