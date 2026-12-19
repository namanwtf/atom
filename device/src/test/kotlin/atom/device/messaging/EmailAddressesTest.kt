package atom.device.messaging

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class EmailAddressesTest {
    @Test
    fun addressesAreSplitAndCleaned() {
        assertEquals(listOf("sam@x.com", "priya@y.org"), EmailAddresses.parse("sam@x.com, priya@y.org").addresses)
        assertEquals(listOf("sam@x.com", "priya@y.org"), EmailAddresses.parse(" sam@x.com;priya@y.org ").addresses)
        assertEquals(listOf("sam@x.com"), EmailAddresses.parse("Sam Lee <sam@x.com>").addresses)
        assertEquals(listOf("a@x.com", "b@y.com"), EmailAddresses.parse("a@x.com b@y.com").addresses)
        assertEquals(listOf("sam@x.com"), EmailAddresses.parse("mailto:sam@x.com, SAM@x.com").addresses)
        assertTrue(EmailAddresses.parse(null).addresses.isEmpty())
    }

    @Test
    fun namesAreNotAddresses() {
        val parsed = EmailAddresses.parse("Sam, priya@y.org")
        assertEquals(listOf("priya@y.org"), parsed.addresses)
        assertEquals(listOf("Sam"), parsed.notAddresses)
        assertEquals(listOf("Sam Lee"), EmailAddresses.parse("Sam Lee").notAddresses)
        assertFalse(EmailAddresses.isAddress("sam@x"))
        assertFalse(EmailAddresses.isAddress("sam x@y.com"))
        assertTrue(EmailAddresses.isAddress("first.last+tag@mail.example.co.uk"))
    }
}
