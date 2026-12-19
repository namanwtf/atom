package atom.app.today

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale

/*
 * ATOM Today: what is waiting for the user, built from data already on the phone. Everything in this file is plain
 * Kotlin (no Android types), so the rules are unit-tested; thin readers in TodaySource feed it.
 */

/** One calendar instance (a repeating event appears once per occurrence). All-day events start at UTC midnight. */
data class CalendarEvent(
    val id: Long,
    val title: String,
    val begin: Long,
    val end: Long,
    val allDay: Boolean,
    val location: String? = null,
)

/** One notification from the history, as the listener stored it. */
data class ChatNotice(
    val key: String,
    val postedAt: Long,
    val packageName: String,
    val appLabel: String,
    val title: String,
    val text: String,
    val conversation: String? = null,
    val category: String? = null,
)

/** One missed call from the call log. */
data class MissedCall(val number: String, val name: String?, val at: Long)

/** A scheduled ATOM task and its next run. */
data class UpcomingTask(val id: String, val name: String, val at: Long)

/** A background ATOM task run that has ended. */
data class FinishedRun(
    val taskId: String,
    val name: String,
    val endedAt: Long,
    val failed: Boolean,
    val summary: String,
    val conversationId: String?,
)

/** Everything the builder knows. A null list means the permission or access behind it is off. */
data class TodayInputs(
    val now: Long,
    val zone: ZoneId,
    /** Today's calendar instances; null without calendar permission. */
    val events: List<CalendarEvent>?,
    /** Notification history; null without notification access. */
    val notices: List<ChatNotice>?,
    /** When each app was last in the foreground (empty without usage access). */
    val lastOpened: Map<String, Long> = emptyMap(),
    /** Keys of notifications still in the shade; null when the listener is not connected. */
    val activeKeys: Set<String>? = null,
    /** Missed calls; null without call log permission. */
    val calls: List<MissedCall>?,
    val tasks: List<UpcomingTask> = emptyList(),
    /** The phone's next alarm clock, from any alarm app. */
    val nextAlarm: Long? = null,
    val finished: List<FinishedRun> = emptyList(),
    /** When the user last looked at the Today screen; results after it are new. */
    val seenAt: Long = 0L,
    /** Bookings the user already added to the calendar or dismissed ([Booking.key]). */
    val bookingsHandled: Set<String> = emptySet(),
    /** Asks the user marked done ([Ask.key]). */
    val asksHandled: Set<String> = emptySet(),
    /** Dates like 03/04 read month first (US style). */
    val monthFirst: Boolean = false,
)

data class EventRow(val id: Long, val title: String, val begin: Long, val end: Long, val allDay: Boolean, val location: String?, val now: Boolean)

/** Two of today's timed events that overlap from [from] to [until]; [first] starts first. */
data class Clash(val first: String, val second: String, val from: Long, val until: Long, val firstId: Long, val secondId: Long)

/** The chats from one person (or group) in one app. */
data class ChatGroup(
    val person: String,
    val app: String,
    val packageName: String,
    val preview: String,
    val at: Long,
    val count: Int,
)

data class CallRow(val who: String, val number: String, val at: Long, val count: Int)

/** What came in from one app that is not a chat (a work app, mail, a delivery, a bank): its newest item and how many. */
data class AppActivity(
    val app: String,
    val packageName: String,
    val title: String,
    val preview: String,
    val at: Long,
    val count: Int,
)

sealed interface AtomItem {
    val at: Long

    data class Task(val id: String, val name: String, override val at: Long) : AtomItem
    data class Alarm(override val at: Long) : AtomItem
    data class Result(val taskId: String, val name: String, override val at: Long, val failed: Boolean, val summary: String, val conversationId: String?) : AtomItem
}

/** The Today screen. Each list is empty when there is nothing to show, and its section is then hidden. */
data class TodayModel(
    val nextUp: List<EventRow> = emptyList(),
    /** Events left today, also those past the shown limit. */
    val eventCount: Int = 0,
    /** Calendar permission is off: show the one-line "Allow calendar" nudge instead of events. */
    val calendarNudge: Boolean = false,
    /** Notification access is off: messages cannot be read. */
    val notificationNudge: Boolean = false,
    val messages: List<ChatGroup> = emptyList(),
    /** Chats waiting, also those past the shown limit. */
    val chatCount: Int = 0,
    val missedCalls: List<CallRow> = emptyList(),
    val missedCallCount: Int = 0,
    val atom: List<AtomItem> = emptyList(),
    /** Apps with new items that are not chats, newest first. */
    val apps: List<AppActivity> = emptyList(),
    /** Apps with new items, also those past the shown limit. */
    val appCount: Int = 0,
    /** Bookings from the notifications that are still ahead and not yet in the calendar, soonest first. */
    val bookings: List<Booking> = emptyList(),
    /** Things people asked the user to do in one-to-one chats, newest first. */
    val asks: List<Ask> = emptyList(),
    /** Timed events left today that overlap each other, soonest first. */
    val clashes: List<Clash> = emptyList(),
) {
    /** Nothing to show in any section (nudges do not count). */
    val isEmpty: Boolean get() =
        nextUp.isEmpty() && messages.isEmpty() && missedCalls.isEmpty() && atom.isEmpty() && apps.isEmpty() && bookings.isEmpty() && asks.isEmpty()
}

object TodayBuilder {
    const val MAX_EVENTS = 6
    const val MAX_CHATS = 5
    const val MAX_CALLS = 3
    const val MAX_ATOM = 5
    const val MAX_APPS = 6
    private const val PREVIEW_MAX = 90
    private const val DAY_MS = 24 * 3_600_000L

    /** Chat apps whose notifications are messages even when they do not file them as such. */
    val MESSENGERS = setOf(
        "com.whatsapp", "com.whatsapp.w4b",
        "org.telegram.messenger", "org.telegram.messenger.web", "org.thunderdog.challegram",
        "org.thoughtcrime.securesms",
        "com.facebook.orca", "com.facebook.mlite",
        "com.discord", "com.slack", "com.microsoft.teams",
        "com.google.android.apps.messaging", "com.samsung.android.messaging", "com.android.mms",
        "com.google.android.apps.dynamite", "com.viber.voip", "jp.naver.line.android", "com.skype.raider",
        "com.kakao.talk", "com.tencent.mm", "im.vector.app", "ch.threema.app", "com.wire",
    )

    /**
     * Notifications that say nothing about the user's day: something running (music, navigation, a download, a
     * workout), the system's own notices, offers and suggestions. Calls have their own section.
     */
    private val NOISE_CATEGORIES = setOf(
        "service", "progress", "transport", "sys", "status", "navigation", "recommendation", "promo", "stopwatch",
        "workout", "location_sharing", "alarm", "call", "missed_call",
    )
    private val NOISE_PACKAGES = setOf(
        "android", "com.android.systemui", "com.android.shell", "com.android.settings", "com.android.vending",
        "com.android.providers.downloads", "com.google.android.gms", "com.google.android.apps.nexuslauncher",
        "com.android.dialer", "com.google.android.dialer", "com.samsung.android.dialer",
        "com.google.android.deskclock", "com.android.deskclock",
    )

    /** A notification that tells the user nothing about their day (see [NOISE_CATEGORIES]); ATOM's own too. */
    fun isNoise(packageName: String, category: String?): Boolean =
        category in NOISE_CATEGORIES || packageName in NOISE_PACKAGES || packageName.startsWith("io.github.namanwtf.atom")

    /** A notification that is a message from someone (not a download, a deal or a system notice). */
    fun isChat(packageName: String, category: String?, conversation: String?): Boolean =
        category == "msg" || packageName in MESSENGERS || !conversation.isNullOrBlank()

    fun build(i: TodayInputs, codeOf: (String) -> String? = { null }): TodayModel {
        val today = Instant.ofEpochMilli(i.now).atZone(i.zone).toLocalDate()
        val dayStart = today.atStartOfDay(i.zone).toInstant().toEpochMilli()
        val dayEnd = today.plusDays(1).atStartOfDay(i.zone).toInstant().toEpochMilli()

        val events = i.events.orEmpty()
            .filter { e -> if (e.allDay) allDayCovers(e, today) else e.end > i.now && e.begin < dayEnd }
            .distinctBy { Triple(it.id, it.begin, it.title) }
            .sortedWith(compareByDescending<CalendarEvent> { it.allDay }.thenBy { it.begin }.thenBy { it.title })
        val nextUp = events.take(MAX_EVENTS).map {
            EventRow(it.id, it.title.ifBlank { "(No title)" }, it.begin, it.end, it.allDay, it.location?.takeIf(String::isNotBlank), now = !it.allDay && it.begin <= i.now)
        }

        val groups = chats(i, codeOf)
        val apps = apps(i, codeOf)
        val clashes = clashes(events, i.now)

        val calls = i.calls.orEmpty()
            .filter { it.at in dayStart..i.now }
            .groupBy { it.number.filter { c -> c.isDigit() || c == '+' }.ifEmpty { it.name ?: it.number } }
            .map { (_, list) ->
                val last = list.maxBy { it.at }
                CallRow(last.name?.takeIf(String::isNotBlank) ?: last.number.ifBlank { "Unknown number" }, last.number, last.at, list.size)
            }
            .sortedByDescending { it.at }

        val horizon = i.now + DAY_MS
        val results = i.finished
            .filter { it.endedAt > i.seenAt && it.endedAt > i.now - DAY_MS && it.endedAt <= i.now }
            .sortedByDescending { it.endedAt }
            .map { AtomItem.Result(it.taskId, it.name, it.endedAt, it.failed, it.summary, it.conversationId) }
        val upcoming = buildList<AtomItem> {
            i.tasks.filter { it.at > i.now && it.at <= horizon }.forEach { add(AtomItem.Task(it.id, it.name, it.at)) }
            i.nextAlarm?.takeIf { it > i.now && it <= horizon }?.let { add(AtomItem.Alarm(it)) }
        }.sortedBy { it.at }

        return TodayModel(
            nextUp = nextUp,
            eventCount = events.size,
            calendarNudge = i.events == null,
            notificationNudge = i.notices == null,
            messages = groups.take(MAX_CHATS),
            chatCount = groups.size,
            missedCalls = calls.take(MAX_CALLS),
            missedCallCount = calls.sumOf { it.count },
            atom = (results + upcoming).take(MAX_ATOM),
            apps = apps.take(MAX_APPS),
            appCount = apps.size,
            bookings = Bookings.find(i.notices.orEmpty(), i.now, i.zone, i.monthFirst, i.bookingsHandled, codeOf).sortedBy { it.start },
            asks = Asks.find(i.notices.orEmpty(), i.now, i.zone, i.monthFirst, i.asksHandled, codeOf),
            clashes = clashes,
        )
    }

    /** A clash shorter than this is back-to-back events whose times touch, not a real overlap. */
    private const val MIN_OVERLAP_MS = 5 * 60_000L
    const val MAX_CLASHES = 3

    /**
     * Pairs of timed events that overlap by at least five minutes and are not over yet. All-day events (birthdays,
     * holidays, "working from home") clash with nothing. The same event twice (two calendars) is not a clash.
     */
    fun clashes(events: List<CalendarEvent>, now: Long): List<Clash> {
        val timed = events.filter { !it.allDay && it.end > it.begin }.sortedWith(compareBy({ it.begin }, { it.end }))
        val out = ArrayList<Clash>()
        for (a in timed.indices) for (b in a + 1 until timed.size) {
            val x = timed[a]
            val y = timed[b]
            if (y.begin >= x.end) break
            val from = maxOf(x.begin, y.begin)
            val until = minOf(x.end, y.end)
            if (until - from < MIN_OVERLAP_MS || until <= now) continue
            if (x.title.trim().equals(y.title.trim(), ignoreCase = true) && x.begin == y.begin && x.end == y.end) continue
            out += Clash(x.title.ifBlank { "(No title)" }, y.title.ifBlank { "(No title)" }, from, until, x.id, y.id)
        }
        return out.sortedBy { it.from }.take(MAX_CLASHES)
    }

    /** All-day events are stored from UTC midnight to the next UTC midnight; compare dates, not instants. */
    private fun allDayCovers(e: CalendarEvent, day: LocalDate): Boolean {
        val first = Instant.ofEpochMilli(e.begin).atZone(ZoneOffset.UTC).toLocalDate()
        val endDay = Instant.ofEpochMilli(e.end).atZone(ZoneOffset.UTC).toLocalDate()
        val last = if (e.end > e.begin && endDay.isAfter(first)) endDay.minusDays(1) else first
        return !day.isBefore(first) && !day.isAfter(last)
    }

    /**
     * Chats waiting: messages from the last 24 hours that came after the user last opened that app, and (when the
     * listener can tell) are still in the shade. One group per person and app, the newest first.
     */
    private fun chats(i: TodayInputs, codeOf: (String) -> String?): List<ChatGroup> {
        val since = i.now - DAY_MS
        val active = i.activeKeys
        return i.notices.orEmpty()
            .asSequence()
            .filter { isChat(it.packageName, it.category, it.conversation) }
            .filter { it.postedAt in since..i.now }
            .filter { it.postedAt > (i.lastOpened[it.packageName] ?: Long.MIN_VALUE) }
            .filter { active == null || it.key in active }
            .filter { it.title.isNotBlank() || it.text.isNotBlank() }
            .groupBy { it.packageName to person(it).lowercase() }
            .map { (_, list) ->
                val last = list.maxBy { it.postedAt }
                ChatGroup(
                    person = person(last),
                    app = last.appLabel.ifBlank { last.packageName },
                    packageName = last.packageName,
                    preview = preview(last.text, codeOf),
                    at = last.postedAt,
                    count = list.flatMap { lines(it.text) }.distinct().size.coerceAtLeast(1),
                )
            }
            .sortedByDescending { it.at }
            .toList()
    }

    /**
     * Everything else that came in: per app, notifications from the last 24 hours that are not chats or noise, came
     * after the user last opened that app and (when the listener can tell) are still in the shade.
     */
    private fun apps(i: TodayInputs, codeOf: (String) -> String?): List<AppActivity> {
        val since = i.now - DAY_MS
        val active = i.activeKeys
        return i.notices.orEmpty()
            .asSequence()
            .filter { !isChat(it.packageName, it.category, it.conversation) && !isNoise(it.packageName, it.category) }
            .filter { it.postedAt in since..i.now }
            .filter { it.postedAt > (i.lastOpened[it.packageName] ?: Long.MIN_VALUE) }
            .filter { active == null || it.key in active }
            .filter { it.title.isNotBlank() || it.text.isNotBlank() }
            .groupBy { it.packageName }
            .map { (pkg, list) ->
                val last = list.maxBy { it.postedAt }
                AppActivity(
                    app = last.appLabel.ifBlank { pkg },
                    packageName = pkg,
                    title = last.title.trim(),
                    preview = preview(last.text, codeOf),
                    at = last.postedAt,
                    count = list.map { it.title.trim() + "\n" + it.text.trim() }.distinct().size,
                )
            }
            .sortedByDescending { it.at }
            .toList()
    }

    private fun person(n: ChatNotice): String = n.conversation?.takeIf { it.isNotBlank() }?.trim() ?: n.title.trim().ifBlank { n.appLabel }

    private fun lines(text: String): List<String> = text.lines().map { it.trim() }.filter { it.isNotEmpty() }

    /**
     * [text] with its one-time code hidden, and any PIN, code or OTP number it names: a booking's text goes into the
     * calendar, which may sync to the cloud.
     */
    fun maskCodes(text: String, codeOf: (String) -> String? = { null }): String {
        var out = text
        codeOf(out)?.let { code -> if (code in out) out = out.replace(code, "••••") }
        return CODE_AFTER_WORD.replace(out) { m -> m.value.replace(m.groupValues[2], "••••") }
    }

    private val CODE_AFTER_WORD = Regex("\\b(pin|otp|passcode|code|password)\\b[^0-9\\n]{0,12}(\\d[\\d -]{2,10}\\d)", RegexOption.IGNORE_CASE)

    /** The newest line, one-time codes hidden, cut to one short line. */
    fun preview(text: String, codeOf: (String) -> String? = { null }): String {
        var line = lines(text).lastOrNull().orEmpty()
        val code = codeOf(line)
        if (code != null) line = if (code in line) line.replace(code, "••••") else line.replace(Regex("\\d{3}[- ]\\d{3}|\\d{4,8}"), "••••")
        return if (line.length <= PREVIEW_MAX) line else line.take(PREVIEW_MAX - 1).trimEnd() + "…"
    }
}

/** Short clock and day labels (pure, so tests can pin the zone and the 12/24-hour choice). */
object TodayFormat {
    /** "Today 7:30 PM", "Tomorrow", "Sat 20 Dec 7:30 PM": when a booking takes place. */
    fun bookingWhen(b: Booking, now: Long, zone: ZoneId, use24h: Boolean): String {
        val day = Instant.ofEpochMilli(b.start).atZone(zone).toLocalDate()
        val today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
        val dayText = when (day) {
            today -> "Today"
            today.plusDays(1) -> "Tomorrow"
            else -> day.format(DateTimeFormatter.ofPattern(if (day.year == today.year) "EEE d MMM" else "EEE d MMM yyyy", Locale.US))
        }
        return if (b.allDay) dayText else dayText + " " + clock(b.start, zone, use24h)
    }

    fun clock(millis: Long, zone: ZoneId, use24h: Boolean): String =
        Instant.ofEpochMilli(millis).atZone(zone).format(DateTimeFormatter.ofPattern(if (use24h) "HH:mm" else "h:mm a", Locale.US))

    /** "9:30", "Tomorrow 7:00" for a time after today. */
    fun clockOrDay(millis: Long, now: Long, zone: ZoneId, use24h: Boolean): String {
        val day = Instant.ofEpochMilli(millis).atZone(zone).toLocalDate()
        val today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
        val clock = clock(millis, zone, use24h)
        return when {
            day == today -> clock
            day == today.plusDays(1) -> "Tomorrow $clock"
            day == today.minusDays(1) -> "Yesterday $clock"
            else -> Instant.ofEpochMilli(millis).atZone(zone).format(DateTimeFormatter.ofPattern("EEE", Locale.US)) + " " + clock
        }
    }

    /** "Tuesday 8 December". */
    fun day(now: Long, zone: ZoneId): String =
        Instant.ofEpochMilli(now).atZone(zone).format(DateTimeFormatter.ofPattern("EEEE d MMMM", Locale.US))

    fun plural(n: Int, one: String, many: String = one + "s"): String = if (n == 1) "1 $one" else "$n $many"
}

/** One line on the widget and the home card. */
data class WidgetRow(val kind: Kind, val title: String, val detail: String) {
    enum class Kind { Story, Event, Chat, App, Call, Atom }
}

/** The top items for the home-screen widget and the compact card on the empty chat. */
object TodayRows {
    const val COUNT = 3

    /**
     * The day's story first when there is one (up to two lines), then one of each kind (next event, newest chat,
     * newest app item, latest missed call, ATOM), then the rest in that order. Several all-day events (birthdays)
     * share one row, after the timed ones.
     */
    fun top(model: TodayModel, now: Long, zone: ZoneId, use24h: Boolean, count: Int = COUNT, story: List<StoryLine> = emptyList()): List<WidgetRow> {
        val stories = story.take(2).map { WidgetRow(WidgetRow.Kind.Story, it.text, it.app) }
        val events = model.clashes.map { clash(it, zone, use24h) } + events(model.nextUp, zone, use24h)
        val chats = model.messages.map { WidgetRow(WidgetRow.Kind.Chat, chatTitle(it), it.preview.ifBlank { it.app }) }
        val apps = model.apps.map { WidgetRow(WidgetRow.Kind.App, appTitle(it), appDetail(it)) }
        val calls = model.missedCalls.map {
            WidgetRow(WidgetRow.Kind.Call, if (it.count > 1) "Missed calls: ${it.who} (${it.count})" else "Missed call: ${it.who}", TodayFormat.clock(it.at, zone, use24h))
        }
        val atom = model.atom.map { atom(it, now, zone, use24h) }
        val lists = listOf(events, chats, apps, calls, atom)
        val firsts = lists.mapNotNull { it.firstOrNull() }
        val rest = lists.flatMap { it.drop(1) }
        return (stories + firsts + rest).take(count)
    }

    /** Timed events one row each; all-day events in one row when there are several ("Birthdays: Ana, Sam"). */
    fun events(rows: List<EventRow>, zone: ZoneId, use24h: Boolean): List<WidgetRow> {
        val (allDay, timed) = rows.partition { it.allDay }
        val out = timed.map { event(it, zone, use24h) }.toMutableList()
        when {
            allDay.size == 1 -> out += event(allDay.single(), zone, use24h)
            allDay.size > 1 -> {
                val birthdays = allDay.mapNotNull { BIRTHDAY.find(it.title)?.groupValues?.get(1)?.trim() }
                out += if (birthdays.size == allDay.size) {
                    WidgetRow(WidgetRow.Kind.Event, "Birthdays: " + birthdays.joinToString(", "), "All day")
                } else {
                    WidgetRow(WidgetRow.Kind.Event, allDay.joinToString(", ") { it.title }, "All day")
                }
            }
        }
        return out
    }

    private val BIRTHDAY = Regex("^(.+?)['’]s birthday$", RegexOption.IGNORE_CASE)

    private fun appTitle(a: AppActivity) = if (a.count > 1) "${a.app} (${a.count})" else a.app

    private fun appDetail(a: AppActivity) = listOf(a.title, a.preview).filter { it.isNotBlank() }.distinct().joinToString(": ").ifBlank { a.app }

    private fun chatTitle(g: ChatGroup) = if (g.count > 1) "${g.person} · ${g.app} (${g.count})" else "${g.person} · ${g.app}"

    fun event(e: EventRow, zone: ZoneId, use24h: Boolean): WidgetRow {
        val time = when {
            e.allDay -> "All day"
            e.now -> "Now, until " + TodayFormat.clock(e.end, zone, use24h)
            else -> TodayFormat.clock(e.begin, zone, use24h)
        }
        return WidgetRow(WidgetRow.Kind.Event, e.title, listOfNotNull(time, e.location).joinToString(" · "))
    }

    /** "Clash: Standup / Dentist", "10:00–10:30". */
    fun clash(c: Clash, zone: ZoneId, use24h: Boolean): WidgetRow =
        WidgetRow(WidgetRow.Kind.Event, "Clash: ${c.first} / ${c.second}", TodayFormat.clock(c.from, zone, use24h) + "–" + TodayFormat.clock(c.until, zone, use24h))

    fun atom(r: AtomItem, now: Long, zone: ZoneId, use24h: Boolean): WidgetRow = when (r) {
        is AtomItem.Task -> WidgetRow(WidgetRow.Kind.Atom, r.name, "Runs " + TodayFormat.clockOrDay(r.at, now, zone, use24h))
        is AtomItem.Alarm -> WidgetRow(WidgetRow.Kind.Atom, "Alarm", TodayFormat.clockOrDay(r.at, now, zone, use24h))
        is AtomItem.Result -> WidgetRow(
            WidgetRow.Kind.Atom,
            r.name,
            (if (r.failed) "Failed " else "Done ") + TodayFormat.clockOrDay(r.at, now, zone, use24h),
        )
    }
}

/** The morning brief's notification text. No model call: counts and the next event only. */
object BriefText {
    /** "Today: 3 events, 5 chats waiting, 1 missed call", or a calm line when there is nothing. */
    fun title(m: TodayModel): String {
        val parts = listOfNotNull(
            m.eventCount.takeIf { it > 0 }?.let { TodayFormat.plural(it, "event") },
            m.clashes.size.takeIf { it > 0 }?.let { TodayFormat.plural(it, "clash", "clashes") },
            m.chatCount.takeIf { it > 0 }?.let { TodayFormat.plural(it, "chat") + " waiting" },
            m.missedCallCount.takeIf { it > 0 }?.let { TodayFormat.plural(it, "missed call") },
            m.appCount.takeIf { it > 0 }?.let { TodayFormat.plural(it, "app") + " with news" },
        )
        return if (parts.isEmpty()) "Today: nothing on your calendar, no chats waiting" else "Today: " + parts.joinToString(", ")
    }

    /** The first clash, then the first event, or the first ATOM item, or a hint to open Today. */
    fun body(m: TodayModel, now: Long, zone: ZoneId, use24h: Boolean): String {
        val clash = m.clashes.firstOrNull()?.let {
            // Once the overlap has begun, when it ends is what helps.
            if (it.from <= now) {
                "${it.first} and ${it.second} overlap until ${TodayFormat.clock(it.until, zone, use24h)}. "
            } else {
                "${it.first} and ${it.second} overlap at ${TodayFormat.clock(it.from, zone, use24h)}. "
            }
        }.orEmpty()
        val next = m.nextUp.firstOrNull { !it.allDay } ?: m.nextUp.firstOrNull()
        if (next != null) {
            val row = TodayRows.event(next, zone, use24h)
            return "${clash}Next: ${row.title}, ${row.detail}"
        }
        if (clash.isNotEmpty()) return clash.trim()
        val task = m.atom.firstOrNull { it !is AtomItem.Result }
        if (task != null) {
            val row = TodayRows.atom(task, now, zone, use24h)
            return "Coming up: ${row.title}, ${row.detail}"
        }
        return "Tap to see your day."
    }

    /** What "Brief me" asks ATOM. */
    const val PROMPT = "Give me a short brief of my day: today's calendar (and any events that overlap), the chats waiting for me, missed calls and anything ATOM has scheduled."
}

/** How often the widget may redraw for new chats. */
object WidgetThrottle {
    const val MIN_GAP_MS = 60_000L

    /** Milliseconds to wait before the next redraw: 0 when the last one is at least a minute old. */
    fun delay(now: Long, lastUpdate: Long): Long {
        val since = now - lastUpdate
        return if (lastUpdate <= 0L || since >= MIN_GAP_MS || since < 0) 0L else MIN_GAP_MS - since
    }
}

/** When the next daily alarm (morning brief, day change) is due. */
object DailyTime {
    /** The next [minuteOfDay] strictly after [now], in [zone]; daylight-saving gaps move it forward. */
    fun next(now: Long, minuteOfDay: Int, zone: ZoneId): Long {
        val m = minuteOfDay.coerceIn(0, 24 * 60 - 1)
        val z = Instant.ofEpochMilli(now).atZone(zone)
        var at = z.toLocalDate().atTime(m / 60, m % 60).atZone(zone)
        if (!at.toInstant().isAfter(z.toInstant())) at = z.toLocalDate().plusDays(1).atTime(m / 60, m % 60).atZone(zone)
        return at.toInstant().toEpochMilli()
    }

    /** One minute after the next local midnight. */
    fun nextDay(now: Long, zone: ZoneId): Long =
        Instant.ofEpochMilli(now).atZone(zone).toLocalDate().plusDays(1).atStartOfDay(zone).plusMinutes(1).toInstant().toEpochMilli()
}

/** The prompts a Today row or section hands to the chat. */
object TodayPrompts {
    fun reply(g: ChatGroup) = "Reply to ${g.person} on ${g.app}: "
    const val SUMMARISE_CHATS = "Summarise my unread messages"
    const val PLAN_DAY = "Look at my calendar for today and help me plan the day"
    fun prepare(e: EventRow, zone: ZoneId, use24h: Boolean) =
        if (e.allDay) "Prepare me for ${e.title} today" else "Prepare me for ${e.title} at ${TodayFormat.clock(e.begin, zone, use24h)}"
    fun clash(c: Clash, zone: ZoneId, use24h: Boolean) =
        "${c.first} and ${c.second} overlap today from ${TodayFormat.clock(c.from, zone, use24h)} to " +
            "${TodayFormat.clock(c.until, zone, use24h)}. Help me sort it out: suggest which to move and a free time for it, " +
            "and ask me before changing my calendar or messaging anyone."
    fun callBack(c: CallRow) = "Text ${c.who} that I missed their call: "
    fun app(a: AppActivity) = "What's new in ${a.app}? "
    fun story(l: StoryLine) = "From ${l.app}: ${l.text} Help me with this: "
}
