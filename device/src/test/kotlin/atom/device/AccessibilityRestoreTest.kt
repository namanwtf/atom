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
    fun switchedOffFromSettingsOrTheQuickSettingsIsTheUsersChoice() {
        assertTrue(AccessibilityRestore.switchedOffByUser(screenOn = true, activePackage = "com.android.settings"))
        assertTrue(AccessibilityRestore.switchedOffByUser(screenOn = true, activePackage = "com.android.systemui"))
        assertTrue(AccessibilityRestore.switchedOffByUser(screenOn = true, activePackage = "com.hihonor.android.settings"))
        // Not known which app was in front: ATOM never turns it back on behind the user's back.
        assertTrue(AccessibilityRestore.switchedOffByUser(screenOn = true, activePackage = null))
    }

    @Test
    fun takenAwayWithTheScreenOffOrInAnotherAppIsThePhonesDoing() {
        assertFalse(AccessibilityRestore.switchedOffByUser(screenOn = false, activePackage = null))
        assertFalse(AccessibilityRestore.switchedOffByUser(screenOn = false, activePackage = "com.android.settings"))
        assertFalse(AccessibilityRestore.switchedOffByUser(screenOn = true, activePackage = "com.instagram.android"))
        assertFalse(AccessibilityRestore.switchedOffByUser(screenOn = true, activePackage = "com.hihonor.android.launcher"))
    }
}
