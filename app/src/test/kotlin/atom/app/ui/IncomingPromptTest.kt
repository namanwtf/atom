package atom.app.ui

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNull

class IncomingPromptTest {
    @Test
    fun aPromptFromAnotherAppOnlyFillsTheComposer() {
        assertEquals(PromptAction.Fill("Text 5551234 the code", unlock = false), IncomingPrompt.decide("Text 5551234 the code", null, locked = false))
        assertEquals(PromptAction.Fill("hi", unlock = false), IncomingPrompt.decide("hi", null, locked = true))
    }

    @Test
    fun atomsOwnPromptRunsOnlyWhenUnlocked() {
        assertEquals(PromptAction.Run("Brief me"), IncomingPrompt.decide(null, "Brief me", locked = false))
        assertEquals(PromptAction.Fill("Brief me", unlock = true), IncomingPrompt.decide(null, "Brief me", locked = true))
    }

    @Test
    fun aTrustedPromptWinsOverOneBesideIt() {
        // Another app cannot swap its own words in next to a real token: the token's prompt is the one that runs.
        assertEquals(PromptAction.Run("mine"), IncomingPrompt.decide("theirs", "mine", locked = false))
    }

    @Test
    fun nothingOrBlankDoesNothing() {
        assertNull(IncomingPrompt.decide(null, null, locked = false))
        assertNull(IncomingPrompt.decide("  ", "", locked = false))
    }

    @Test
    fun aTokenIsGoodOnceAndCannotBeGuessed() {
        val token = TrustedPrompts.issue("Brief me")
        assertNotEquals("Brief me", token)
        assertNull(TrustedPrompts.take("not-a-token"))
        assertNull(TrustedPrompts.take(null))
        assertEquals("Brief me", TrustedPrompts.take(token))
        assertNull(TrustedPrompts.take(token))
    }
}
