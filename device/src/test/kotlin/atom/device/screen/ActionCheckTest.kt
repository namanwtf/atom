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

    private fun node(shape: Long, text: String, box: Box) = ActionCheck.Node(shape, text + ActionCheck.SEP, box)

    private val networkRow = Box(0, 820, 1080, 950)
    private val storageRow = Box(0, 1700, 1080, 1830)

    /** Settings' main list: the Network & internet row and the Storage row with its summary [storage]. */
    private fun home(storage: String = "41% used - 4.72 GB free") = listOf(
        node(1, "Network & internet", Box(40, 840, 1040, 890)),
        node(2, "Mobile, Wi-Fi, hotspot", Box(40, 890, 1040, 930)),
        node(3, "Storage", Box(40, 1720, 1040, 1770)),
        node(4, storage, Box(40, 1770, 1040, 1810)),
    )

    /** Settings in front, window 7, showing [nodes]; [more] windows next to it. */
    private fun settingsHome(nodes: List<ActionCheck.Node>?, vararg more: Pair<Int, Long>) =
        ActionCheck.Reading(mapOf(7 to settings) + more, target = 7, nodes = nodes)

    @Test
    fun aTapThatChangedNothingInItsWindowIsNeverDone() {
        // The E2E v1/v2 case: notifications, then open_app Settings, then a tap that the fault dropped. Before the fix
        // the shade closing and Settings coming to the front made the two looks differ; now both read the window the
        // element is in, and only app windows by what they are, so a dropped tap reads the same before and after.
        val seen = ActionCheck.seen(settingsHome(home()), settingsHome(home()), events = false, aim = networkRow)
        assertEquals(false, seen.changed)
        assertFalse(seen.confirmed)
        assertTrue(seen.nothing, "nothing happened in the app: the other way is tried")
        assertEquals(ActionOutcome.Unconfirmed, ActionCheck.outcomeOf(seen))
    }

    @Test
    fun textTheAppRefreshedOnItsOwnIsNoProof() {
        // E2E v2 on 42e1435: Settings came back to the front and refreshed its Storage summary while the dropped tap
        // on Network & internet was checked. Only text outside the tapped row changed: not done, and not retried
        // (something did happen).
        val d = ActionCheck.diff(settingsHome(home()), settingsHome(home("40% used - 4.78 GB free")), aim = networkRow)
        assertEquals(false, d.changed)
        assertEquals(listOf("40% used - 4.78 GB free"), d.elsewhere)
        val seen = ActionCheck.seen(settingsHome(home()), settingsHome(home("40% used - 4.78 GB free")), events = false, aim = networkRow)
        assertFalse(seen.confirmed)
        assertFalse(seen.nothing)
        // The same text change inside the element that was tapped is its reaction.
        assertEquals(true, ActionCheck.changed(settingsHome(home()), settingsHome(home("40% used - 4.78 GB free")), aim = storageRow))
        // With no element (a scroll, a swipe) any text counts: a scrolled list shows other rows in the same places.
        assertEquals(true, ActionCheck.changed(settingsHome(home()), settingsHome(home("40% used - 4.78 GB free"))))
    }

    @Test
    fun aLateUpdateElsewhereIsNoProof() {
        // E2E v1 on 82dfd1d (a slow runner): open_app, then the tap the fault dropped came back "done, the screen
        // changed". Settings was still loading after open_app reported settled. A change away from the tapped row (a
        // card loading lower down) is not the tap's effect: not done, and not retried either.
        val card = home() + node(5, "Suggestion", Box(40, 2000, 1040, 2100))
        val d = ActionCheck.diff(settingsHome(home()), settingsHome(card), aim = networkRow)
        assertEquals(false, d.changed)
        assertTrue(d.other)
        val seen = ActionCheck.seen(settingsHome(home()), settingsHome(card), events = false, aim = networkRow)
        assertFalse(seen.confirmed)
        assertFalse(seen.nothing)
        // With no element (a scroll) it counts.
        assertEquals(true, ActionCheck.changed(settingsHome(home()), settingsHome(card)))
    }

    @Test
    fun theLookBeforeMustHoldStill() {
        // Two looks before the tap: a card loading elsewhere does not matter, rows moving under the element do (and a
        // tap is then never reported done: its effect could not be told apart).
        val card = home() + node(5, "Suggestion", Box(40, 2000, 1040, 2100))
        assertTrue(ActionCheck.steady(settingsHome(home()), settingsHome(card), networkRow))
        val moved = home().map { it.copy(box = Box(it.box.left, it.box.top + 150, it.box.right, it.box.bottom + 150)) }
        assertFalse(ActionCheck.steady(settingsHome(home()), settingsHome(moved), networkRow))
        assertFalse(ActionCheck.steady(settingsHome(home()), settingsHome(home(), 8 to dialog), networkRow), "a window came up")
        assertTrue(ActionCheck.steady(settingsHome(null), settingsHome(null)), "unreadable both times: nothing seen moving")
        assertFalse(ActionCheck.steady(settingsHome(home()), settingsHome(card)), "no element: any change")
    }

    @Test
    fun aWindowThatWentAwayOnItsOwnIsNoChange() {
        // Settings' starting window was still listed before the tap and is gone after: not the tap's doing.
        val before = settingsHome(home(), 9 to splash)
        assertEquals(false, ActionCheck.changed(before, settingsHome(home()), aim = networkRow))
    }

    @Test
    fun anUnreadableLookIsNeverTakenForAChange() {
        // The window could not be read on one side (still coming up): unknown, not changed. Before the fix the windows
        // alone were hashed on that side, so it always differed from the full look on the other.
        assertNull(ActionCheck.changed(settingsHome(null), settingsHome(home())))
        assertNull(ActionCheck.changed(settingsHome(home()), settingsHome(null)))
        assertNull(ActionCheck.changed(null, settingsHome(home())))
    }

    @Test
    fun whatAnAppDoesOnATapIsAChange() {
        val page = listOf(node(9, "Internet", Box(40, 300, 1040, 380)), node(10, "AndroidWifi", Box(40, 380, 1040, 420)))
        assertEquals(true, ActionCheck.changed(settingsHome(home()), settingsHome(page), aim = networkRow), "the page changed")
        val toggled = home().mapIndexed { i, n -> if (i == 0) n.copy(shape = 99) else n }
        assertEquals(true, ActionCheck.changed(settingsHome(home()), settingsHome(toggled), aim = networkRow), "its state changed")
        assertEquals(true, ActionCheck.changed(settingsHome(home()), settingsHome(home(), 8 to dialog), aim = networkRow), "a dialog opened")
        assertEquals(true, ActionCheck.changed(settingsHome(null), settingsHome(null, 8 to dialog)), "even unreadable")
        val next = ActionCheck.Reading(mapOf(8 to settings), target = 7, nodes = null)
        assertEquals(true, ActionCheck.changed(settingsHome(home()), next), "a new page in a new window, the old one closed")
        val renamed = ActionCheck.Reading(mapOf(7 to dialog), target = 7, nodes = home())
        assertEquals(true, ActionCheck.changed(settingsHome(home()), renamed), "the window itself changed")
        assertEquals("a new window opened", ActionCheck.diff(settingsHome(home()), settingsHome(home(), 8 to dialog)).why)
    }

    @Test
    fun aTapInTheOpenShadeIsComparedThere() {
        // A quick-settings tile: the target is the shade (a system window, so not among the app windows); its content
        // is what is compared.
        val tile = Box(0, 200, 270, 400)
        val before = ActionCheck.Reading(mapOf(7 to settings), target = 3, nodes = listOf(node(5, "Wi-Fi", tile)), onSystem = true)
        val after = before.copy(nodes = listOf(node(6, "Wi-Fi", tile)))
        assertEquals(true, ActionCheck.changed(before, after, aim = tile))
        assertEquals(false, ActionCheck.changed(before, before, aim = tile))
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
        val seen = ActionCheck.seen(settingsHome(home()), settingsHome(home()), shadeOnly.changedApart(ActionCheck.SYSTEM_UI), networkRow)
        assertTrue(seen.nothing)
    }
}
