package atom.device.messaging

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PhoneNumbersTest {
    @Test
    fun cleansSpacesDashesAndBrackets() {
        assertEquals("+919876543210", PhoneNumbers.clean("+91 98765-43210"))
        assertEquals("5551234567", PhoneNumbers.clean("(555) 123-4567"))
        assertEquals("+447700900123", PhoneNumbers.clean("0044 7700 900123"))
        assertEquals("", PhoneNumbers.clean("  "))
    }

    @Test
    fun addsTheCountryCodeOfTheSimOrNetwork() {
        assertEquals("+919876543210", PhoneNumbers.international("98765 43210", "IN"))
        assertEquals("+919876543210", PhoneNumbers.international("098765 43210", "in"))
        assertEquals("+15551234567", PhoneNumbers.international("(555) 123-4567", "US"))
        assertEquals("+447700900123", PhoneNumbers.international("07700 900123", "GB"))
        assertEquals("+971501234567", PhoneNumbers.international("050 123 4567", "AE"))
        assertEquals("+6591234567", PhoneNumbers.international("9123 4567", "SG"))
    }

    @Test
    fun keepsACountryCodeAlreadyThere() {
        assertEquals("+447700900123", PhoneNumbers.international("+44 7700 900123", "IN"))
        assertEquals("+447700900123", PhoneNumbers.international("0044 7700 900123", "IN"))
        // Written with the code but without "+".
        assertEquals("+919876543210", PhoneNumbers.international("919876543210", "IN"))
        assertEquals("+15551234567", PhoneNumbers.international("1 555 123 4567", "US"))
    }

    @Test
    fun anUnknownCountryKeepsTheNumberAsItIs() {
        assertEquals("5551234", PhoneNumbers.international("555-1234", null))
        assertEquals("5551234", PhoneNumbers.international("555 1234", "ZZ"))
        assertNull(PhoneNumbers.callingCode("ZZ"))
        assertEquals("971", PhoneNumbers.callingCode("ae"))
    }

    @Test
    fun whatsAppTakesDigitsOnly() {
        assertEquals("919876543210", PhoneNumbers.whatsAppDigits("98765 43210", "IN"))
        assertEquals("447700900123", PhoneNumbers.whatsAppDigits("+44 7700 900123", "US"))
    }

    @Test
    fun twoSpellingsOfOneNumberShareAKey() {
        assertEquals(PhoneNumbers.key("+91 98765 43210", "IN"), PhoneNumbers.key("098765-43210", "IN"))
        assertEquals(PhoneNumbers.key("+91 98765 43210", null), PhoneNumbers.key("+919876543210", null))
        assertTrue(PhoneNumbers.key("98765 43210", "IN") != PhoneNumbers.key("98123 45678", "IN"))
    }

    @Test
    fun tellsANumberFromAName() {
        assertTrue(PhoneNumbers.looksLikeNumber("5551234"))
        assertTrue(PhoneNumbers.looksLikeNumber("+1 (555) 123-4567"))
        assertFalse(PhoneNumbers.looksLikeNumber("Mum"))
        assertFalse(PhoneNumbers.looksLikeNumber("Sam 2"))
        assertFalse(PhoneNumbers.looksLikeNumber("12"))
        assertFalse(PhoneNumbers.looksLikeNumber(""))
    }
}
