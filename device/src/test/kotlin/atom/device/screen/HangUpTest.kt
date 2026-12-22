package atom.device.screen

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Phone test zq, run 51143376983: on "Call 5551234" the model tapped "End call" on the call it had just started. */
class HangUpTest {
    private val dialer = "com.google.android.dialer"

    @Test fun theZqTapOnEndCallIsRefused() {
        assertEquals(HangUp.NOTE, HangUp.refusal(listOf("End call"), dialer, "Call 5551234"))
    }

    @Test fun hangUpLabels() {
        assertTrue(HangUp.ends("End call", dialer))
        assertTrue(HangUp.ends("Hang up", ""))
        assertTrue(HangUp.ends("Disconnect", null))
        assertTrue(HangUp.ends("End", dialer))
        assertTrue(HangUp.ends("End", "com.samsung.android.incallui"))
        // "End" outside a phone app, and other words, are ordinary taps.
        assertFalse(HangUp.ends("End", "com.example.game"))
        assertFalse(HangUp.ends("Call", dialer))
        assertFalse(HangUp.ends("Weekend call notes", dialer))
        assertFalse(HangUp.ends(null, dialer))
    }

    @Test fun theUsersOwnWordsMayAskToEndIt() {
        for (w in listOf("Call mum and hang up after it rings", "end the call", "Hang it up", "decline the incoming call", "reject this call", "Cut the call")) {
            assertNull(HangUp.refusal(listOf("End call"), dialer, w), w)
        }
        assertFalse(HangUp.asksToEnd("Call 5551234"))
        assertFalse(HangUp.asksToEnd("Call the end of the street cafe"))
    }

    @Test fun outsideATaskOrOnAnotherButtonItRuns() {
        assertNull(HangUp.refusal(listOf("End call"), dialer, null))
        assertNull(HangUp.refusal(listOf("Speaker"), dialer, "Call 5551234"))
        assertNull(HangUp.refusal(emptyList(), dialer, "Call 5551234"))
    }
}
