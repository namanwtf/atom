package atom.device.messaging

import atom.device.messaging.MessageLinks.App
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class MessageLinksTest {
    @Test
    fun smsGoesToTheCleanedNumber() {
        assertEquals("smsto:+15551234567", MessageLinks.sms("+1 555-123-4567"))
        assertEquals("smsto:5551234", MessageLinks.sms("555 1234"))
    }

    @Test
    fun whatsAppLinkCarriesDigitsAndTheEncodedText() {
        assertEquals(
            "https://api.whatsapp.com/send?phone=919876543210&text=I%27m%20running%20late%20%26%20stuck",
            MessageLinks.whatsApp("919876543210", "I'm running late & stuck"),
        )
        // Anything but digits is dropped from the number; non-ASCII text is UTF-8 percent-encoded.
        assertEquals(
            "https://api.whatsapp.com/send?phone=447700900123&text=caf%C3%A9%3F",
            MessageLinks.whatsApp("+44 7700 900123", "café?"),
        )
    }

    @Test
    fun telegramLinkCarriesTheInternationalNumber() {
        assertEquals("tg://msg?to=%2B447700900123&text=hi%20there", MessageLinks.telegram("+44 7700 900123", "hi there"))
    }

    @Test
    fun appNamesInCommonSpellings() {
        assertEquals(App.Sms, MessageLinks.app(null))
        assertEquals(App.Sms, MessageLinks.app("SMS"))
        assertEquals(App.Sms, MessageLinks.app("text message"))
        assertEquals(App.WhatsApp, MessageLinks.app("WhatsApp"))
        assertEquals(App.WhatsApp, MessageLinks.app("whats app"))
        assertEquals(App.Telegram, MessageLinks.app("Telegram"))
        assertNull(MessageLinks.app("signal"))
    }

    @Test
    fun whatsAppBusinessIsTheFallback() {
        assertEquals(listOf("com.whatsapp", "com.whatsapp.w4b"), App.WhatsApp.packages)
    }
}
