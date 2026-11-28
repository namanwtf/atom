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
        assertTrue(ElementNames.isName("networkAndInternet".replace(Regex("([a-z])([A-Z])"), "$1 $2")))
        assertFalse(ElementNames.isName("n5 "))
    }
}
