package atom.device

import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.test.Test

class AccessibilityRestoreTest {
    @Test
    fun splitsTheEnabledList() {
        assertEquals(emptyList<String>(), AccessibilityRestore.splitServices(null))
        assertEquals(emptyList<String>(), AccessibilityRestore.splitServices(""))
        assertEquals(listOf("a/.B", "c/d.E"), AccessibilityRestore.splitServices("a/.B::c/d.E:"))
    }

    @Test
    fun quotesForTheShell() {
        assertEquals("'a/b.C:d/.E'", AccessibilityRestore.shellQuote("a/b.C:d/.E"))
        assertEquals("'x'\\''y'", AccessibilityRestore.shellQuote("x'y"))
        assertEquals("'a\$B'", AccessibilityRestore.shellQuote("a\$B"))
    }

    @Test
    fun switchedOffWithTheScreenOnIsTheUsersChoice() {
        // Settings, the quick settings, the accessibility shortcut from any app: ATOM never turns it back on.
        assertTrue(AccessibilityRestore.switchedOffByUser(screenOn = true))
    }

    @Test
    fun takenAwayWithTheScreenOffIsThePhonesDoing() {
        assertFalse(AccessibilityRestore.switchedOffByUser(screenOn = false))
    }
}
