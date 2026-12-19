package atom.app.today

import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId

/** A booking found in a notification: what, when, and which app said so. Shown in Today with "Add to calendar". */
data class Booking(
    /** Stable across reloads, so an added or dismissed booking stays gone. */
    val key: String,
    val title: String,
    val app: String,
    val packageName: String,
    /** Start in millis. For an all-day booking, local midnight of that day. */
    val start: Long,
    val allDay: Boolean,
    /** The notification's text, for the event's notes, with codes and PINs hidden. */
    val detail: String,
)

/**
 * Finds bookings (tickets, tables, flights, trains, appointments, check-ins) in the day's notifications and reads
 * their date and time. Plain Kotlin and on the phone only: nothing goes to a model. It errs toward missing a booking
 * rather than inventing one: it needs a booking word and a date or day word, and skips offers, cancellations and
 * anything already past.
 */
object Bookings {
    const val MAX = 4
    private const val HOUR_MS = 3_600_000L
    private const val HORIZON_DAYS = 400L

    // Android's pattern engine is stricter than the computer's: braces and brackets are always escaped or avoided.
    private val BOOKING = Regex(
        "\\b(booking|booked|reservation|reserved|e-?tickets?|tickets?|pnr|boarding pass|check-?in|itinerary|" +
            "appointment|table for|your table|seats? confirmed|order for the show)\\b",
        RegexOption.IGNORE_CASE,
    )
    private val NOT_A_BOOKING = Regex(
        "\\b(cancell?ed|cancell?ation|refund(ed)?|book now|offer|sale|discount|cashback|coupon|% off|win|waitlist(ed)?|" +
            "otp|verification code)\\b",
        RegexOption.IGNORE_CASE,
    )

    // Whole month names or their exact short forms only, so "Junction", "approve" or "deck" are never months.
    private const val MONTHS = "january|february|march|april|may|june|july|august|september|october|november|december|" +
        "jan|feb|mar|apr|jun|jul|aug|sept|sep|oct|nov|dec"
    private val ISO = Regex("\\b(20\\d\\d)-(\\d\\d?)-(\\d\\d?)\\b")
    private val NUMERIC = Regex("\\b(\\d\\d?)[/.-](\\d\\d?)[/.-](20\\d\\d|\\d\\d)\\b")
    private val DAY_MONTH = Regex(
        "\\b(\\d\\d?)(?:st|nd|rd|th)?[ -]?($MONTHS)\\b\\.?(?:,?[ -]?(20\\d\\d))?\\b",
        RegexOption.IGNORE_CASE,
    )
    private val MONTH_DAY = Regex(
        "\\b($MONTHS)\\b\\.? (\\d\\d?)(?:st|nd|rd|th)?\\b(?:,? (20\\d\\d)\\b)?",
        RegexOption.IGNORE_CASE,
    )
    private val SPACES = Regex("\\s+")
    private val RELATIVE = Regex("\\b(today|tonight|tomorrow)\\b", RegexOption.IGNORE_CASE)

    /** 7:30 pm, 7.30pm, 19:30, 7 pm. A bare "19.30" is not taken: it is too often a price or a date. */
    private val TIME_COLON = Regex("\\b([01]?\\d|2[0-3]):([0-5]\\d)(?:\\s*([ap])\\.?m\\.?)?(?![\\d:])", RegexOption.IGNORE_CASE)
    private val TIME_DOT_AMPM = Regex("\\b(1[0-2]|0?[1-9])\\.([0-5]\\d)\\s*([ap])\\.?m\\b\\.?", RegexOption.IGNORE_CASE)
    private val TIME_HOUR_AMPM = Regex("\\b(1[0-2]|0?[1-9])\\s*([ap])\\.?m\\b\\.?", RegexOption.IGNORE_CASE)

    /** When a booking takes place: a day, and a time when the text gives one. */
    data class When(val date: LocalDate, val time: LocalTime?)

    /**
     * Bookings in [notices] that still lie ahead, newest notification first, one per booking. [handled] holds the keys
     * the user already added or dismissed. [monthFirst] reads 03/04/2027 as March 4 (US style) instead of 3 April.
     */
    fun find(
        notices: List<ChatNotice>,
        now: Long,
        zone: ZoneId,
        monthFirst: Boolean = false,
        handled: Set<String> = emptySet(),
        codeOf: (String) -> String? = { null },
    ): List<Booking> {
        val until = now + HORIZON_DAYS * 24 * HOUR_MS
        return notices
            .asSequence()
            .filter { it.postedAt <= now && !TodayBuilder.isNoise(it.packageName, it.category) }
            .sortedByDescending { it.postedAt }
            .mapNotNull { n ->
                val text = listOf(n.title, n.text).filter { it.isNotBlank() }.joinToString("\n")
                if (!BOOKING.containsMatchIn(text) || NOT_A_BOOKING.containsMatchIn(text)) return@mapNotNull null
                val w = readWhen(text, n.postedAt, zone, monthFirst) ?: return@mapNotNull null
                val allDay = w.time == null
                val start = if (allDay) w.date.atStartOfDay(zone).toInstant().toEpochMilli()
                else LocalDateTime.of(w.date, w.time).atZone(zone).toInstant().toEpochMilli()
                // Ahead of now; an all-day booking counts for the whole of its day.
                val ends = if (allDay) w.date.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli() else start
                if (ends <= now || start > until) return@mapNotNull null
                val title = n.title.trim().ifBlank { n.appLabel.ifBlank { n.packageName } }
                Booking(
                    // Hashed: the key is kept on the phone in plain settings, so it never holds the title itself.
                    key = Asks.keyOf("${n.packageName}|$start|${title.lowercase().replace(SPACES, " ")}"),
                    title = title,
                    app = n.appLabel.ifBlank { n.packageName },
                    packageName = n.packageName,
                    start = start,
                    allDay = allDay,
                    detail = TodayBuilder.maskCodes(n.text.trim(), codeOf),
                )
            }
            .filter { it.key !in handled }
            .distinctBy { it.packageName to it.start }
            .take(MAX)
            .toList()
    }

    /**
     * The first date in [text] and the first time outside it. A date without a year is the next such date on or
     * after the day the notification came ([sentAt]); "today", "tonight" and "tomorrow" count from that day too.
     */
    fun readWhen(text: String, sentAt: Long, zone: ZoneId, monthFirst: Boolean = false): When? {
        val sentDay = Instant.ofEpochMilli(sentAt).atZone(zone).toLocalDate()
        val found = listOfNotNull(
            ISO.find(text)?.let { m -> m to date(m.groupValues[1].toInt(), m.groupValues[2].toInt(), m.groupValues[3].toInt()) },
            NUMERIC.find(text)?.let { m ->
                val a = m.groupValues[1].toInt()
                val b = m.groupValues[2].toInt()
                val y = m.groupValues[3].toInt().let { if (it < 100) 2000 + it else it }
                m to (if (monthFirst) date(y, a, b) else date(y, b, a))
            },
            DAY_MONTH.find(text)?.let { m -> m to dated(sentDay, month(m.groupValues[2]), m.groupValues[1].toInt(), m.groupValues[3]) },
            MONTH_DAY.find(text)?.let { m -> m to dated(sentDay, month(m.groupValues[1]), m.groupValues[2].toInt(), m.groupValues[3]) },
            RELATIVE.find(text)?.let { m ->
                m to (if (m.groupValues[1].equals("tomorrow", ignoreCase = true)) sentDay.plusDays(1) else sentDay)
            },
        ).filter { it.second != null }.minByOrNull { it.first.range.first } ?: return null
        val (match, date) = found
        // The date's own digits (20.12.2026, 2026-12-20) are blanked so they are never read as a time.
        val rest = text.replaceRange(match.range, " ".repeat(match.range.last - match.range.first + 1))
        return When(date ?: return null, timeIn(rest))
    }

    /** The first clock time in [text] (7:30 pm, 7.30pm, 19:30, 7 pm), or null. */
    internal fun timeIn(text: String): LocalTime? {
        val colon = TIME_COLON.find(text)?.let { m ->
            m.range.first to clock(m.groupValues[1].toInt(), m.groupValues[2].toInt(), m.groupValues[3])
        }
        val dot = TIME_DOT_AMPM.find(text)?.let { m ->
            m.range.first to clock(m.groupValues[1].toInt(), m.groupValues[2].toInt(), m.groupValues[3])
        }
        val hour = TIME_HOUR_AMPM.find(text)?.let { m -> m.range.first to clock(m.groupValues[1].toInt(), 0, m.groupValues[2]) }
        return listOfNotNull(colon, dot, hour).filter { it.second != null }.minByOrNull { it.first }?.second
    }

    private fun clock(h: Int, m: Int, ampm: String): LocalTime? {
        val hour = when (ampm.lowercase()) {
            "a" -> if (h == 12) 0 else h
            "p" -> if (h == 12) 12 else h + 12
            else -> h
        }
        return if (hour in 0..23 && m in 0..59 && (ampm.isEmpty() || h in 1..12)) LocalTime.of(hour, m) else null
    }

    private fun month(name: String): Int = when (name.lowercase().take(3)) {
        "jan" -> 1; "feb" -> 2; "mar" -> 3; "apr" -> 4; "may" -> 5; "jun" -> 6
        "jul" -> 7; "aug" -> 8; "sep" -> 9; "oct" -> 10; "nov" -> 11; else -> 12
    }

    private fun date(y: Int, m: Int, d: Int): LocalDate? = runCatching { LocalDate.of(y, m, d) }.getOrNull()

    /** A day and month, in the given year or else the next time it comes round from [from]. */
    private fun dated(from: LocalDate, m: Int, d: Int, year: String): LocalDate? {
        if (year.isNotEmpty()) return date(year.toInt(), m, d)
        val thisYear = date(from.year, m, d) ?: date(from.year + 1, m, d) ?: return null
        return if (thisYear.isBefore(from)) date(from.year + 1, m, d) else thisYear
    }
}
