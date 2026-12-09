package atom.device.messaging

import atom.device.screen.Box
import atom.device.screen.VisibleNode
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class CallScreenTest {
    private val screen = Box(0, 0, 1080, 2400)

    private fun node(
        id: String? = null,
        text: String? = null,
        desc: String? = null,
        box: Box = Box(0, 0, 100, 100),
        clickable: Boolean = true,
        enabled: Boolean = true,
    ) = VisibleNode(id, text, desc, clickable, false, enabled, box)

    @Test
    fun googleDialerCallButtonByItsViewId() {
        val nodes = listOf(
            node("com.google.android.dialer:id/digits", "5551234", box = Box(40, 600, 1040, 760)),
            node("com.google.android.dialer:id/dialpad_floating_action_button", desc = "dial", box = Box(460, 2100, 620, 2260)),
        )
        assertEquals(1, CallScreen.callButton(nodes, screen))
    }

    @Test
    fun aCallButtonByItsLabelLowOnTheScreen() {
        val nodes = listOf(
            node(text = "Call", box = Box(40, 200, 300, 260)), // a heading or tab at the top: not the button
            node(desc = "Video call", box = Box(200, 2100, 360, 2260)),
            node(desc = "Call", box = Box(460, 2100, 620, 2260)),
        )
        assertEquals(2, CallScreen.callButton(nodes, screen))
        assertNull(CallScreen.callButton(listOf(node(desc = "Call", box = Box(460, 2100, 620, 2260), clickable = false)), screen))
        assertNull(CallScreen.callButton(listOf(node(desc = "Call log", box = Box(460, 2100, 620, 2260))), screen))
    }

    @Test
    fun theInCallScreenByItsHangUpButton() {
        assertTrue(CallScreen.inCall(listOf(node("com.google.android.dialer:id/incall_end_call", desc = "End call"))))
        assertTrue(CallScreen.inCall(listOf(node("com.samsung.android.incallui:id/endCallButton"))))
        assertTrue(CallScreen.inCall(listOf(node(desc = "Hang up"))))
        assertFalse(CallScreen.inCall(listOf(node("com.google.android.dialer:id/dialpad_floating_action_button", desc = "dial"))))
        assertFalse(CallScreen.inCall(listOf(node("com.example:id/append_call_note", text = "Weekend"))))
    }

    @Test
    fun aSimChoice() {
        assertTrue(CallScreen.asksForSim(listOf(node(text = "SIM 1"), node(text = "SIM 2"), node(text = "Call with"))))
        assertFalse(CallScreen.asksForSim(listOf(node(text = "SIM 1 · 4G"))))
    }
}
