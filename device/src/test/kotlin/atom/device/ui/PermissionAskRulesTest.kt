package atom.device.ui

import atom.ui.permission.PermissionAsk
import atom.ui.permission.PermissionAsks
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** A queued ask is shown only while it is fresh and something it asks for is still missing (#68). */
class PermissionAskRulesTest {
    private val notifications = "android.permission.POST_NOTIFICATIONS"
    private fun ask(perms: List<String>, at: Long = 0) = PermissionAsk("k", "Notifications", "why", perms, raisedAt = at)

    @Test
    fun grantedMeanwhileIsDropped() {
        assertFalse(PermissionAsks.stillWanted(ask(listOf(notifications)), now = 60_000) { true })
    }

    @Test
    fun stillMissingIsShown() {
        assertTrue(PermissionAsks.stillWanted(ask(listOf(notifications)), now = 60_000) { false })
        // Several permissions: shown while any one is missing.
        val two = ask(listOf("a", "b"))
        assertTrue(PermissionAsks.stillWanted(two, now = 1) { it == "a" })
        assertFalse(PermissionAsks.stillWanted(two, now = 1) { true })
    }

    @Test
    fun staleIsDroppedEvenIfMissing() {
        assertFalse(PermissionAsks.stillWanted(ask(listOf(notifications)), now = PermissionAsks.STALE_MS + 1) { false })
    }

    @Test
    fun specialAccessCannotBeCheckedAndStaysWhileFresh() {
        assertTrue(PermissionAsks.stillWanted(ask(emptyList()), now = 1) { true })
    }
}
