package atom.app.agent

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Learned steps run again without the model only for nearly the same request, and never after they failed. */
class LearnedReplayTest {
    private fun routine(request: String, misses: Int = 0) = LearnedSteps.Routine(
        words = LearnedSteps.words(request), apps = listOf("Settings"),
        steps = listOf("open the app Settings", "tap \"Network & internet\""), savedAt = 1L, request = request, misses = misses,
    )

    @Test
    fun theSameRequestReplays() {
        val r = routine("Open the Settings app and tap Network & internet")
        assertTrue(LearnedReplay.closeEnough("Open the Settings app and tap Network & internet", r))
        assertTrue(LearnedReplay.closeEnough("open settings app, tap network & internet", r))
    }

    @Test
    fun aDifferentRequestOnlyGetsTheHint() {
        val r = routine("Open the Settings app and tap Network & internet")
        assertFalse(LearnedReplay.closeEnough("Open the Settings app and tap Display", r))
    }

    @Test
    fun stepsThatFailedSinceAreNotReplayed() {
        val r = routine("Open the Settings app and tap Network & internet", misses = 1)
        assertFalse(LearnedReplay.closeEnough("Open the Settings app and tap Network & internet", r))
    }

    @Test
    fun blanksAreFilledOnlyForARequestOfTheSameShapeThatDidNotFailSince() {
        val r = routine("Make a note called Groceries").copy(template = "Make a note called {1}", filled = listOf("open the app Notes", "tap {1}"))
        assertEquals(mapOf(1 to "Packing"), LearnedReplay.values("make a note called Packing", r))
        assertNull(LearnedReplay.values("delete the note called Packing", r))
        assertNull(LearnedReplay.values("make a note called Packing", r.copy(misses = 1)))
        assertNull(LearnedReplay.values("make a note called Packing", r.copy(template = "")))
    }
}
