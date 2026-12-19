package atom.app.today

import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.time.temporal.TemporalAdjusters

/** Something a person asked the user to do in a chat, shown in Today with "Remind me". */
data class Ask(
    /** Stable across reloads, so a done or reminded ask stays as the user left it. */
    val key: String,
    val person: String,
    val app: String,
    val packageName: String,
    /** The message, one line, one-time codes already hidden. */
    val text: String,
    val at: Long,
    /** When it is wanted by, if the message says (a day, or a day and a time). */
    val due: Due? = null,
)

data class Due(val date: LocalDate, val time: LocalTime?)

/**
 * Finds requests in one-to-one chats ("can you send me the slides by 6 pm?", "please call the plumber", "don't forget
 * to pay rent") and reads when they are wanted by. Plain Kotlin and on the phone only: nothing goes to a model. It
 * errs toward missing an ask rather than inventing one: it needs a request phrase with a doing word, and leaves out
 * group chats, where a request is often for someone else.
 */
object Asks {
    const val MAX = 4
    private const val MIN_MS = 60_000L

    // Android's pattern engine is stricter than the computer's: braces and brackets are always escaped or avoided.
    private const val DO = "send|share|forward|call|ring|check|bring|pick up|get|buy|book|pay|look at|review|sign|" +
        "approve|reply|confirm|text|email|mail|fix|finish|submit|update|drop|tell|ask|print|order|transfer|return|" +
        "collect|grab|sort out|arrange|schedule|join|come|help|send over|have a look"
    private val ASK = Regex(
        "\\b(?:(?:can|could|would|will) (?:you|u)(?: please| pls| plz| just| also| quickly)? (?:$DO)\\b|" +
            "(?:please|pls|plz|kindly) (?:$DO)\\b|" +
            "(?:don'?t|do not|dont) forget\\b|remember to\\b|" +
            "(?:send|share|forward|email|mail|text) (?:me|us)\\b|let me know\\b|call me\\b|" +
            "need you to\\b)",
        RegexOption.IGNORE_CASE,
    )
    private val NOT_AN_ASK = Regex("\\b(otp|verification code|unsubscribe|offer|discount|cashback)\\b", RegexOption.IGNORE_CASE)
    private val WEEKDAY = Regex("\\b(monday|tuesday|wednesday|thursday|friday|saturday|sunday)\\b", RegexOption.IGNORE_CASE)
    private val SPACES = Regex("\\s+")

    /**
     * Asks in the chats of [notices], newest first, one per person and app. [handled] holds the keys the user marked
     * done. An ask whose day has already passed is left out.
     */
    fun find(
        notices: List<ChatNotice>,
        now: Long,
        zone: ZoneId,
        monthFirst: Boolean = false,
        handled: Set<String> = emptySet(),
        codeOf: (String) -> String? = { null },
    ): List<Ask> {
        val today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
        return notices
            .asSequence()
            .filter { it.postedAt <= now && !TodayBuilder.isNoise(it.packageName, it.category) }
            .filter { TodayBuilder.isChat(it.packageName, it.category, it.conversation) && it.conversation.isNullOrBlank() }
            .sortedByDescending { it.postedAt }
            .mapNotNull { n ->
                // The newest message in full for reading, and as Today shows it (short, codes hidden) for display.
                val full = n.text.lines().map { it.trim() }.lastOrNull { it.isNotEmpty() }.orEmpty()
                if (full.isBlank() || !ASK.containsMatchIn(full) || NOT_AN_ASK.containsMatchIn(full)) return@mapNotNull null
                val line = TodayBuilder.preview(n.text, codeOf)
                val due = readDue(full, n.postedAt, zone, monthFirst)
                if (due != null && due.date.isBefore(today)) return@mapNotNull null
                val person = n.title.trim().ifBlank { n.appLabel.ifBlank { n.packageName } }
                Ask(
                    // Hashed: the key is kept on the phone in plain settings, so it never holds the message itself.
                    key = keyOf("${n.packageName}|${person.lowercase()}|${full.lowercase().replace(SPACES, " ")}"),
                    person = person,
                    app = n.appLabel.ifBlank { n.packageName },
                    packageName = n.packageName,
                    text = line,
                    at = n.postedAt,
                    due = due,
                )
            }
            .filter { it.key !in handled }
            .distinctBy { it.packageName to it.person.lowercase() }
            .take(MAX)
            .toList()
    }

    /** A short hash standing for [raw], for keys kept in plain settings. */
    internal fun keyOf(raw: String): String =
        java.security.MessageDigest.getInstance("SHA-256").digest(raw.toByteArray(Charsets.UTF_8))
            .take(12).joinToString("") { "%02x".format(it) }

    /**
     * When [text] wants it by: a date (as bookings read them, "today", "tomorrow"), else a weekday ("by Friday": the
     * next Friday, or the same day), else a bare time ("by 6 pm": that day, or the next if it had passed when sent).
     */
    fun readDue(text: String, sentAt: Long, zone: ZoneId, monthFirst: Boolean = false): Due? {
        Bookings.readWhen(text, sentAt, zone, monthFirst)?.let { return Due(it.date, it.time) }
        val sent = Instant.ofEpochMilli(sentAt).atZone(zone)
        WEEKDAY.find(text)?.let { m ->
            val day = DayOfWeek.valueOf(m.groupValues[1].uppercase())
            val date = sent.toLocalDate().with(TemporalAdjusters.nextOrSame(day))
            val rest = text.replaceRange(m.range, " ".repeat(m.range.last - m.range.first + 1))
            return Due(date, Bookings.timeIn(rest))
        }
        val time = Bookings.timeIn(text) ?: return null
        val date = if (time.isAfter(sent.toLocalTime())) sent.toLocalDate() else sent.toLocalDate().plusDays(1)
        return Due(date, time)
    }

    /**
     * When to remind the user: an hour before a due time; at 9:00 on a later due day; otherwise in two hours. Never
     * sooner than ten minutes from [now], and never at night (22:00 to 7:00 moves to 9:00).
     */
    fun remindAt(ask: Ask, now: Long, zone: ZoneId): Long {
        val nowAt = Instant.ofEpochMilli(now).atZone(zone)
        val today = nowAt.toLocalDate()
        val due = ask.due
        val base = when {
            due?.time != null -> LocalDateTime.of(due.date, due.time).atZone(zone).toInstant().toEpochMilli() - 60 * MIN_MS
            due != null && due.date.isAfter(today) -> due.date.atTime(9, 0).atZone(zone).toInstant().toEpochMilli()
            else -> now + 120 * MIN_MS
        }
        val at = maxOf(base, now + 10 * MIN_MS)
        if (due?.time != null) return at
        val local = Instant.ofEpochMilli(at).atZone(zone)
        return when {
            local.hour >= 22 -> local.toLocalDate().plusDays(1).atTime(9, 0).atZone(zone).toInstant().toEpochMilli()
            local.hour < 7 -> local.toLocalDate().atTime(9, 0).atZone(zone).toInstant().toEpochMilli()
            else -> at
        }
    }
}
