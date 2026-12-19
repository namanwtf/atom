package atom.app.today

import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AsksTest {
    private val zone = ZoneId.of("Asia/Kolkata")
    private fun at(text: String): Long = LocalDateTime.parse(text).atZone(zone).toInstant().toEpochMilli()

    // Friday 18 December 2026, 10:00.
    private val now = at("2026-12-18T10:00")

    private fun chat(text: String, person: String = "Sam", conversation: String? = null, pkg: String = "com.whatsapp", postedAt: Long = now - 600_000L) =
        ChatNotice("k-${text.hashCode()}-$person", postedAt, pkg, "WhatsApp", person, text, conversation, category = "msg")

    private fun asks(vararg n: ChatNotice, handled: Set<String> = emptySet()) = Asks.find(n.toList(), now, zone, handled = handled)

    @Test
    fun findsRequestsInOneToOneChats() {
        val found = asks(chat("Can you send me the slides by 6 pm?"))
        assertEquals(1, found.size)
        assertEquals("Sam", found[0].person)
        assertEquals(Due(LocalDate.of(2026, 12, 18), LocalTime.of(18, 0)), found[0].due)
        assertEquals(1, asks(chat("pls call the plumber")).size)
        assertEquals(1, asks(chat("Don't forget to pay the rent")).size)
        assertEquals(1, asks(chat("Let me know when you land")).size)
    }

    @Test
    fun leavesOutChatterGroupsAndOffers() {
        assertTrue(asks(chat("Are we still on for lunch?")).isEmpty())
        assertTrue(asks(chat("Can you believe it")).isEmpty())
        assertTrue(asks(chat("Can you send the deck?", person = "Lee", conversation = "Book club")).isEmpty())
        assertTrue(asks(chat("Please share your OTP to get the offer")).isEmpty())
        assertTrue(asks(ChatNotice("x", now - 60_000L, "com.android.shell", "Shell", "Sam", "Can you send it", category = "msg")).isEmpty())
    }

    @Test
    fun onePerPersonNewestFirstAndDoneStaysGone() {
        val older = chat("Can you check the invoice?", postedAt = now - 3_600_000L)
        val newer = chat("Could you also send the report on Monday?", postedAt = now - 60_000L)
        val found = asks(older, newer, chat("Please book the cab", person = "Priya"))
        assertEquals(listOf("Sam", "Priya"), found.map { it.person })
        assertEquals("Could you also send the report on Monday?", found[0].text)
        assertEquals(Due(LocalDate.of(2026, 12, 21), null), found[0].due)
        assertEquals(listOf("Priya"), asks(newer, chat("Please book the cab", person = "Priya"), handled = setOf(found[0].key)).map { it.person })
    }

    @Test
    fun keysHoldNoMessageText() {
        val key = asks(chat("Can you send me the slides?"))[0].key
        assertTrue("slides" !in key && "Sam" !in key)
        assertNotEquals(key, asks(chat("Can you send me the notes?"))[0].key)
    }

    @Test
    fun readsDueDays() {
        assertEquals(Due(LocalDate.of(2026, 12, 18), null), Asks.readDue("send it by friday", now, zone))
        assertEquals(Due(LocalDate.of(2026, 12, 19), LocalTime.of(9, 0)), Asks.readDue("call me tomorrow at 9am", now, zone))
        assertEquals(Due(LocalDate.of(2026, 12, 19), LocalTime.of(8, 0)), Asks.readDue("send it by 8 am", now, zone))
        assertNull(Asks.readDue("send it when you can", now, zone))
    }

    @Test
    fun passedDaysAreLeftOut() {
        assertTrue(Asks.find(listOf(chat("Can you send it by 17 Dec 2026?")), now, zone).isEmpty())
    }

    @Test
    fun remindsAtSensibleTimes() {
        fun ask(due: Due?) = Ask("k", "Sam", "WhatsApp", "com.whatsapp", "x", now, due)
        // An hour before a due time.
        assertEquals(at("2026-12-18T17:00"), Asks.remindAt(ask(Due(LocalDate.of(2026, 12, 18), LocalTime.of(18, 0))), now, zone))
        // A due time very soon: ten minutes from now.
        assertEquals(now + 600_000L, Asks.remindAt(ask(Due(LocalDate.of(2026, 12, 18), LocalTime.of(10, 30))), now, zone))
        // A later day without a time: 9:00 that day.
        assertEquals(at("2026-12-21T09:00"), Asks.remindAt(ask(Due(LocalDate.of(2026, 12, 21), null)), now, zone))
        // No day: in two hours.
        assertEquals(at("2026-12-18T12:00"), Asks.remindAt(ask(null), now, zone))
        // Never at night: 21:30 plus two hours moves to 9:00 the next day.
        assertEquals(at("2026-12-19T09:00"), Asks.remindAt(ask(null), at("2026-12-18T21:30"), zone))
    }
}
