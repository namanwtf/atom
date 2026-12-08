package atom.device.messaging

import atom.device.messaging.ContactMatch.Candidate
import atom.device.messaging.ContactMatch.Pick
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

class ContactMatchTest {
    private fun pick(query: String, vararg c: Pair<String, String>, country: String? = "IN") =
        ContactMatch.pick(query, c.map { Candidate(it.first, it.second) }, country)

    @Test
    fun anExactNameWinsOverLongerOnes() {
        assertEquals(Pick.One("Mum", "+919876543210"), pick("mum", "Mum" to "+91 98765 43210", "Mumtaz Ali" to "+91 99999 99999"))
    }

    @Test
    fun namesMatchInAnyCase() {
        assertEquals(Pick.One("Sam Lee", "+919876543210"), pick("SAM LEE", "Sam Lee" to "+919876543210", "Sam Patel" to "+919812345678"))
    }

    @Test
    fun aFirstNameFindsThePersonWhoseNameHasThatWord() {
        assertEquals(Pick.One("Sam Lee", "+919876543210"), pick("Sam", "Sam Lee" to "+919876543210", "Samantha Ray" to "+919812345678"))
    }

    @Test
    fun onePersonSavedTwiceWithTheSameNumberIsOne() {
        val p = pick("Sam", "Sam Lee" to "+91 98765 43210", "Sam Lee" to "098765-43210")
        assertEquals(Pick.One("Sam Lee", "+919876543210"), p)
    }

    @Test
    fun twoPeopleMeansAsking() {
        val p = pick("Sam", "Sam Lee" to "+919876543210", "Sam Patel" to "+919812345678")
        assertEquals(listOf("Sam Lee", "Sam Patel"), assertIs<Pick.Many>(p).options.map { it.name })
    }

    @Test
    fun onePersonWithTwoDifferentNumbersMeansAsking() {
        val p = pick("Sam", "Sam Lee" to "+919876543210", "Sam Lee" to "+919812345678")
        assertEquals(2, assertIs<Pick.Many>(p).options.size)
    }

    @Test
    fun theOptionsAreCapped() {
        val many = (1..9).map { "Sam $it" to "+9198765432$it$it" }.toTypedArray()
        val p = pick("Sam", *many)
        assertEquals(ContactMatch.MAX_OPTIONS, assertIs<Pick.Many>(p).options.size)
    }

    @Test
    fun nobodyIsNone() {
        assertEquals(Pick.None, pick("Zed"))
        assertEquals(Pick.None, pick("Zed", "Zed" to "", "Zed" to "12"))
    }

    @Test
    fun aNumberIsUsedAsItIs() {
        assertEquals(Pick.One(null, "5551234"), pick("555-1234", "Someone" to "+15559999999"))
        assertEquals(Pick.One(null, "+447700900123"), pick("+44 7700 900123"))
    }
}
