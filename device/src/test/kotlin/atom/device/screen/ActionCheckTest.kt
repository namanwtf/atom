package atom.device.screen

import atom.core.tool.ActionOutcome
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ActionCheckTest {
    @Test
    fun aChangedScreenConfirmsAndOnlyACompletelyStillOneIsRetried() {
        val changed = ActionCheck.seen(1L, 2L, events = true)
        assertTrue(changed.confirmed)
        assertFalse(changed.nothing)
        assertEquals(ActionOutcome.Confirmed, ActionCheck.outcomeOf(changed))

        val still = ActionCheck.seen(1L, 1L, events = false)
        assertFalse(still.confirmed)
        assertTrue(still.nothing, "same content and no event: try the other way")
        assertEquals(ActionOutcome.Unconfirmed, ActionCheck.outcomeOf(still))

        // Events but the same content: something happened that the outline does not show (a background save, a
        // ripple). Not confirmed, and never repeated.
        val eventsOnly = ActionCheck.seen(1L, 1L, events = true)
        assertFalse(eventsOnly.confirmed)
        assertFalse(eventsOnly.nothing)

        // The screen could not be read: the window events decide, and nothing is retried blind.
        assertTrue(ActionCheck.seen(null, 5L, events = true).confirmed)
        assertFalse(ActionCheck.seen(1L, null, events = false).confirmed)
        assertFalse(ActionCheck.seen(1L, null, events = false).nothing)
    }

    @Test
    fun theSecondTryUsesTheOtherWay() {
        assertEquals(ActionCheck.TapWay.Gesture, ActionCheck.retryWay(ActionCheck.TapWay.Click, element = true))
        assertEquals(ActionCheck.TapWay.Click, ActionCheck.retryWay(ActionCheck.TapWay.Gesture, element = true))
        assertEquals(ActionCheck.TapWay.Gesture, ActionCheck.retryWay(ActionCheck.TapWay.Gesture, element = false))
    }

    @Test
    fun aPointRetryPicksTheElementUnderIt() {
        val list = listOf(
            TapArea.Candidate("n1", Box(0, 0, 1080, 2400), clickable = false),
            TapArea.Candidate("n2", Box(0, 400, 1080, 600), clickable = true),
            TapArea.Candidate("n3", Box(40, 420, 200, 580), clickable = false),
        )
        assertEquals("n2", ActionCheck.elementAt(500, 500, list)?.id, "clickable first")
        assertEquals("n1", ActionCheck.elementAt(500, 1000, list)?.id)
        assertNull(ActionCheck.elementAt(2000, 500, list))
    }

    @Test
    fun theSignatureFollowsContentAndOrder() {
        val a = ActionCheck.Signature().add("Settings").add(true).add(12).value
        val b = ActionCheck.Signature().add("Settings").add(true).add(12).value
        val c = ActionCheck.Signature().add("Settings").add(false).add(12).value
        val d = ActionCheck.Signature().add(12).add(true).add("Settings").value
        assertEquals(a, b)
        assertTrue(a != c && a != d)
    }

    @Test
    fun faultsDropOnlyTheCountedAttempts() {
        ActionFaults.missTaps = 2
        assertTrue(ActionFaults.miss())
        assertTrue(ActionFaults.miss())
        assertFalse(ActionFaults.miss())
        assertEquals(0, ActionFaults.missTaps)
    }

    @Test
    fun aRetryIsWordedPlainly() {
        assertEquals(
            "Tapped n4 \"Save\" had no visible effect, so ATOM tried again as a touch (Tapped n4 \"Save\" by touch at (10,20)), and that worked",
            ActionCheck.describeRetry("Tapped n4 \"Save\"", "as a touch (Tapped n4 \"Save\" by touch at (10,20))", worked = true),
        )
    }

    @Test
    fun anElementNamedInsteadOfItsIdIsFoundByItsText() {
        val labels = listOf(
            ElementNames.Label("Search settings", clickable = true),
            ElementNames.Label("Network & internet", clickable = false),
            ElementNames.Label("Network & internet", clickable = true),
            ElementNames.Label("Do Not Disturb", clickable = true),
            ElementNames.Label(null, clickable = true),
        )
        assertEquals(2, ElementNames.match("network-internet", labels), "same words, the clickable one")
        assertEquals(2, ElementNames.match("Network and Internet", labels))
        assertEquals(3, ElementNames.match("do_not_disturb", labels))
        assertEquals(0, ElementNames.match("search", labels), "a label that contains the name")
        assertNull(ElementNames.match("n12", labels), "real ids are never matched by text")
        assertNull(ElementNames.match("12", labels))
        assertNull(ElementNames.match("ok", labels), "too short")
        assertNull(ElementNames.match("bluetooth", labels))
        assertEquals(2, ElementNames.match("network_and_internet", labels))
        assertEquals(2, ElementNames.match("networkAndInternet", labels))
        assertFalse(ElementNames.isName("n5 "))
    }

    private val settings = ActionCheck.Signature().add(1).add("Settings").value
    private val splash = ActionCheck.Signature().add(1).add("Splash Screen com.android.settings").value
    private val dialog = ActionCheck.Signature().add(1).add("Dialog").value

    /** Settings in front, window 7, with the home page's content [content]; [more] windows next to it. */
    private fun settingsHome(content: Long?, vararg more: Pair<Int, Long>) =
        ActionCheck.Reading(mapOf(7 to settings) + more, target = 7, content = content)

    @Test
    fun aTapThatChangedNothingInItsWindowIsNeverDone() {
        // The E2E v1/v2 case: notifications, then open_app Settings, then a tap that the fault dropped. Before the fix
        // the shade closing and Settings coming to the front made the two looks differ; now both read the window the
        // element is in, and only app windows by what they are, so a dropped tap reads the same before and after.
        val seen = ActionCheck.seen(settingsHome(42L), settingsHome(42L), events = false)
        assertEquals(false, seen.changed)
        assertFalse(seen.confirmed)
        assertTrue(seen.nothing, "nothing happened in the app: the other way is tried")
        assertEquals(ActionOutcome.Unconfirmed, ActionCheck.outcomeOf(seen))
    }

    @Test
    fun aWindowThatWentAwayOnItsOwnIsNoChange() {
        // Settings' starting window was still listed before the tap and is gone after: not the tap's doing.
        val before = settingsHome(42L, 9 to splash)
        assertEquals(false, ActionCheck.changed(before, settingsHome(42L)))
    }

    @Test
    fun anUnreadableLookIsNeverTakenForAChange() {
        // The window could not be read on one side (still coming up): unknown, not changed. Before the fix the windows
        // alone were hashed on that side, so it always differed from the full look on the other.
        assertNull(ActionCheck.changed(settingsHome(null), settingsHome(42L)))
        assertNull(ActionCheck.changed(settingsHome(42L), settingsHome(null)))
        assertNull(ActionCheck.changed(null, settingsHome(42L)))
    }

    @Test
    fun whatAnAppDoesOnATapIsAChange() {
        assertEquals(true, ActionCheck.changed(settingsHome(42L), settingsHome(43L)), "the page changed")
        assertEquals(true, ActionCheck.changed(settingsHome(42L), settingsHome(42L, 8 to dialog)), "a dialog opened")
        assertEquals(true, ActionCheck.changed(settingsHome(null), settingsHome(null, 8 to dialog)), "even unreadable")
        val next = ActionCheck.Reading(mapOf(8 to settings), target = 7, content = null)
        assertEquals(true, ActionCheck.changed(settingsHome(42L), next), "a new page in a new window, the old one closed")
        val renamed = ActionCheck.Reading(mapOf(7 to dialog), target = 7, content = 42L)
        assertEquals(true, ActionCheck.changed(settingsHome(42L), renamed), "the window itself changed")
    }

    @Test
    fun aTapInTheOpenShadeIsComparedThere() {
        // A quick-settings tile: the target is the shade (a system window, so not among the app windows); its content
        // is what is compared.
        val before = ActionCheck.Reading(mapOf(7 to settings), target = 3, content = 10L, onSystem = true)
        assertEquals(true, ActionCheck.changed(before, before.copy(content = 11L)))
        assertEquals(false, ActionCheck.changed(before, before))
    }

    @Test
    fun theShadeClosingIsNotTheAppsReaction() {
        val shadeOnly = atom.device.Settle(settled = true, changed = true, packages = setOf("com.android.systemui"))
        assertFalse(shadeOnly.changedApart(ActionCheck.SYSTEM_UI))
        assertTrue(shadeOnly.changedApart(emptySet()), "aimed at the shade, its events count")
        assertTrue(atom.device.Settle(true, true, setOf("com.android.systemui", "com.android.settings")).changedApart(ActionCheck.SYSTEM_UI))
        assertTrue(atom.device.Settle(true, true, emptySet()).changedApart(ActionCheck.SYSTEM_UI), "an app not known counts")
        assertFalse(atom.device.Settle(true, false, emptySet()).changedApart(emptySet()))

        // So a dropped tap with only the shade's events is retried the other way instead of left unconfirmed.
        val seen = ActionCheck.seen(settingsHome(42L), settingsHome(42L), shadeOnly.changedApart(ActionCheck.SYSTEM_UI))
        assertTrue(seen.nothing)
    }
}
