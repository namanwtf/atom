package atom.device.screen

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class SensitiveTapsTest {
    @Test
    fun paymentButtons() {
        for (label in listOf("Pay", "Pay ₹499", "PAY NOW", "Place order", "Buy now", "Proceed to Pay", "Pay ₹1,299.00 now", "Pay with UPI", "Send money", "Subscribe", "Rs. 250 Pay")) {
            assertEquals(SensitiveTaps.Kind.Payment, SensitiveTaps.kind(label), label)
        }
    }

    @Test
    fun deleteAndPostButtons() {
        for (label in listOf("Delete", "Delete for everyone", "Move to trash", "Factory reset", "Uninstall", "Empty trash")) {
            assertEquals(SensitiveTaps.Kind.Delete, SensitiveTaps.kind(label), label)
        }
        for (label in listOf("Post", "Publish", "Tweet", "Share post")) {
            assertEquals(SensitiveTaps.Kind.Post, SensitiveTaps.kind(label), label)
        }
    }

    @Test
    fun sendingAMessageAndOrdinaryButtonsDoNotAsk() {
        for (label in listOf("Send", "Send message", "Reply", "Payment methods", "Delete filter text", "Post office near me", "Payments", "Buy again list", "Subscriptions", "Checkout", "Add to cart", "OK", "", null, "Pay your bills on time with reminders every month")) {
            assertNull(SensitiveTaps.kind(label), label.toString())
        }
    }
}
