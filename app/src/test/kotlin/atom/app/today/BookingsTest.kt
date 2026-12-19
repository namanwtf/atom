package atom.app.today

import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class BookingsTest {
    private val zone = ZoneId.of("Asia/Kolkata")
    private fun at(text: String): Long = LocalDateTime.parse(text).atZone(zone).toInstant().toEpochMilli()
    private val now = at("2026-12-18T10:00")

    private fun notice(text: String, title: String = "", app: String = "Tickets", pkg: String = "com.example.tickets", postedAt: Long = now - 3_600_000L) =
        ChatNotice("k-${text.hashCode()}", postedAt, pkg, app, title, text, category = null)

    private fun whenOf(text: String, monthFirst: Boolean = false) = Bookings.readWhen(text, now, zone, monthFirst)

    @Test
    fun readsCommonDateAndTimeForms() {
        assertEquals(Bookings.When(LocalDate.of(2026, 12, 20), LocalTime.of(19, 30)), whenOf("Table for 2 on 20 Dec at 7:30 PM"))
        assertEquals(Bookings.When(LocalDate.of(2026, 12, 20), LocalTime.of(19, 30)), whenOf("Dec 20, 2026 7.30pm"))
        assertEquals(Bookings.When(LocalDate.of(2026, 12, 21), LocalTime.of(6, 5)), whenOf("PNR 4521234567 Train 12951 on 21-12-2026 dep 06:05"))
        assertEquals(Bookings.When(LocalDate.of(2026, 12, 21), LocalTime.of(6, 5)), whenOf("on 2026-12-21 06:05"))
        assertEquals(Bookings.When(LocalDate.of(2026, 12, 19), LocalTime.of(21, 0)), whenOf("Your table tomorrow at 9 pm"))
        assertEquals(Bookings.When(LocalDate.of(2026, 12, 18), null), whenOf("Check-in tonight, see you"))
        assertEquals(Bookings.When(LocalDate.of(2027, 1, 3), LocalTime.of(10, 0)), whenOf("Appointment 3rd Jan 10:00"))
    }

    @Test
    fun dateDigitsAreNeverReadAsTheTime() {
        assertEquals(Bookings.When(LocalDate.of(2026, 12, 20), null), whenOf("Booking for 20.12.2026 confirmed"))
        assertEquals(Bookings.When(LocalDate.of(2026, 12, 20), null), whenOf("Booking on 2026-12-20, total 19.30"))
    }

    @Test
    fun usStyleDatesReadMonthFirst() {
        assertEquals(LocalDate.of(2027, 3, 4), whenOf("Tickets for 03/04/2027", monthFirst = true)?.date)
        assertEquals(LocalDate.of(2027, 4, 3), whenOf("Tickets for 03/04/2027")?.date)
    }

    @Test
    fun aDateWithoutAYearIsTheNextOne() {
        assertEquals(LocalDate.of(2027, 1, 5), whenOf("Booking on 5 Jan")?.date)
        assertEquals(LocalDate.of(2026, 12, 25), whenOf("Booking on 25 December")?.date)
    }

    @Test
    fun findsBookingsAheadAndSkipsTheRest() {
        val found = Bookings.find(
            listOf(
                notice("Your table for 2 is booked for 20 Dec at 7:30 PM", title = "Spice Garden"),
                notice("Flat 20% off! Book now for 24 Dec", title = "Deals"),
                notice("Your booking for 21 Dec has been cancelled", title = "Hotel"),
                notice("Your order arrives on 22 Dec", title = "Parcel"),
                notice("Booking confirmed for 10 Dec 2026", title = "Old"),
                notice("Your OTP for booking on 23 Dec is 482913", title = "Bank"),
            ),
            now, zone,
        )
        assertEquals(listOf("Spice Garden"), found.map { it.title })
        val b = found.single()
        assertEquals(at("2026-12-20T19:30"), b.start)
        assertEquals(false, b.allDay)
    }

    @Test
    fun anAllDayBookingCountsForItsWholeDay() {
        val b = Bookings.find(listOf(notice("Check-in today at your hotel", title = "Hotel")), at("2026-12-18T22:00"), zone).single()
        assertTrue(b.allDay)
        assertEquals(LocalDate.of(2026, 12, 18).atStartOfDay(zone).toInstant().toEpochMilli(), b.start)
    }

    @Test
    fun handledBookingsStayGone() {
        val n = notice("E-ticket: show on 20 Dec at 6:00 pm", title = "Movie")
        val first = Bookings.find(listOf(n), now, zone).single()
        assertTrue(Bookings.find(listOf(n), now, zone, handled = setOf(first.key)).isEmpty())
        // The same booking sent twice by one app is listed once.
        assertEquals(1, Bookings.find(listOf(n, n.copy(key = "again", postedAt = now - 60_000L)), now, zone).size)
    }

    @Test
    fun bookingsShowInTodaySoonestFirst() {
        val m = TodayBuilder.build(
            TodayInputs(
                now = now,
                zone = zone,
                events = emptyList(),
                notices = listOf(
                    notice("Flight booked for 2 Jan 08:15", title = "Air", pkg = "com.example.air", app = "Air"),
                    notice("Table booked for 19 Dec 20:00", title = "Bistro", pkg = "com.example.food", app = "Food"),
                ),
                calls = emptyList(),
            ),
        )
        assertEquals(listOf("Bistro", "Air"), m.bookings.map { it.title })
        assertEquals("Tomorrow 8:00 PM", TodayFormat.bookingWhen(m.bookings[0], now, zone, use24h = false))
        assertEquals("Sat 2 Jan 2027 08:15", TodayFormat.bookingWhen(m.bookings[1], now, zone, use24h = true))
    }

    @Test
    fun noDateMeansNoBooking() {
        assertNull(whenOf("Your booking is confirmed"))
        assertTrue(Bookings.find(listOf(notice("Your booking is confirmed")), now, zone).isEmpty())
    }

    @Test
    fun wordsThatStartLikeMonthsAreNotMonths() {
        assertEquals(Bookings.When(LocalDate.of(2026, 12, 20), LocalTime.of(14, 5)), whenOf("Ticket: Clapham Junction 14:05 to Waterloo, 20 Dec"))
        assertNull(whenOf("can you approve 2 invoices"))
        assertNull(whenOf("Deck 3 seats confirmed"))
    }

    @Test
    fun keysHoldNoTitleAndNotesHideCodes() {
        val b = Bookings.find(listOf(notice("Booking confirmed for 20 Dec at 7 pm. Show PIN 482193 at check-in", title = "Dr. Rao appointment")), now, zone).single()
        assertTrue("rao" !in b.key.lowercase())
        assertTrue("482193" !in b.detail, b.detail)
        assertTrue("PIN" in b.detail)
    }
}
