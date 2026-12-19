package atom.app.today

import android.Manifest
import android.app.AlarmManager
import android.app.usage.UsageStatsManager
import android.content.Context
import android.content.pm.PackageManager
import android.provider.CalendarContract
import android.provider.CallLog
import atom.app.ui.chat.HomeSuggestionsSource
import atom.automation.Automations
import atom.automation.task.RunStatus
import atom.context.notifications.AtomNotificationListener
import atom.context.notifications.Notifications
import atom.context.sources.Otp
import java.time.Instant
import java.time.ZoneId
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** The user's Today switches: the morning brief and when the Today screen was last looked at. */
class TodayPrefs(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences(NAME, Context.MODE_PRIVATE)

    var briefOn: Boolean
        get() = prefs.getBoolean(BRIEF_ON, false)
        set(value) = prefs.edit().putBoolean(BRIEF_ON, value).apply()

    /** Minute of the day the brief is posted, 08:00 by default. */
    var briefMinute: Int
        get() = prefs.getInt(BRIEF_MINUTE, DEFAULT_BRIEF_MINUTE)
        set(value) = prefs.edit().putInt(BRIEF_MINUTE, value.coerceIn(0, 24 * 60 - 1)).apply()

    var seenAt: Long
        get() = prefs.getLong(SEEN_AT, 0L)
        set(value) = prefs.edit().putLong(SEEN_AT, value).apply()

    /** At least one "ATOM Today" widget is on a home screen (kept by the widget's enable and disable calls). */
    var widgetsOn: Boolean
        get() = prefs.getBoolean(WIDGETS_ON, false)
        set(value) = prefs.edit().putBoolean(WIDGETS_ON, value).apply()

    /** "Your day so far" is on: the user agreed that today's notifications go to their model ([DayStories]). */
    var storyOn: Boolean
        get() = prefs.getBoolean(STORY_ON, false)
        set(value) = prefs.edit().putBoolean(STORY_ON, value).apply()

    /** The kept story, one "app<TAB>package<TAB>text" line per item, sealed at rest (atom.core.io.AtRest). */
    var story: List<StoryLine>
        get() = atom.core.io.AtRest.openTextOr(prefs.getString(STORY, null).orEmpty(), "").lines().mapNotNull { line ->
            val p = line.split('\t')
            if (p.size == 3 && p[2].isNotBlank()) StoryLine(p[0], p[2], p[1].ifBlank { null }) else null
        }
        set(value) = prefs.edit().putString(
            STORY,
            atom.core.io.AtRest.sealText(
                value.joinToString("\n") { l ->
                    listOf(l.app, l.packageName.orEmpty(), l.text).joinToString("\t") { it.replace('\t', ' ').replace('\n', ' ') }
                },
            ),
        ).apply()

    /** When the kept story was written, and the newest notification it read. */
    var storyAt: Long
        get() = prefs.getLong(STORY_AT, 0L)
        set(value) = prefs.edit().putLong(STORY_AT, value).apply()

    var storyBasis: Long
        get() = prefs.getLong(STORY_BASIS, 0L)
        set(value) = prefs.edit().putLong(STORY_BASIS, value).apply()

    /** Bookings added to the calendar or dismissed, newest last; the oldest drop off past [MAX_HANDLED]. */
    var bookingsHandled: List<String>
        get() = prefs.getString(BOOKINGS_HANDLED, null).orEmpty().lines().filter { it.isNotBlank() }
        set(value) = prefs.edit().putString(BOOKINGS_HANDLED, value.takeLast(MAX_HANDLED).joinToString("\n")).apply()

    fun handleBooking(key: String) {
        bookingsHandled = bookingsHandled.filter { it != key } + key.replace('\n', ' ')
    }

    /** Asks marked done, newest last; the oldest drop off past [MAX_HANDLED]. */
    var asksHandled: List<String>
        get() = prefs.getString(ASKS_HANDLED, null).orEmpty().lines().filter { it.isNotBlank() }
        set(value) = prefs.edit().putString(ASKS_HANDLED, value.takeLast(MAX_HANDLED).joinToString("\n")).apply()

    fun handleAsk(key: String) {
        asksHandled = asksHandled.filter { it != key } + key.replace('\n', ' ')
    }

    /** Reminders the user set from Today, one "key<TAB>at<TAB>person<TAB>app<TAB>package<TAB>text" line each, sealed at rest. */
    var reminders: List<Reminder>
        get() = atom.core.io.AtRest.openTextOr(prefs.getString(REMINDERS, null).orEmpty(), "").lines().mapNotNull { line ->
            val p = line.split('\t')
            val at = p.getOrNull(1)?.toLongOrNull()
            if (p.size == 6 && at != null) Reminder(p[0], at, p[2], p[3], p[4], p[5]) else null
        }
        set(value) = prefs.edit().putString(
            REMINDERS,
            atom.core.io.AtRest.sealText(
                value.takeLast(MAX_REMINDERS).joinToString("\n") { r ->
                    listOf(r.key, r.at.toString(), r.person, r.app, r.packageName, r.text).joinToString("\t") { it.replace('\t', ' ').replace('\n', ' ') }
                },
            ),
        ).apply()

    companion object {
        private const val BOOKINGS_HANDLED = "bookings_handled"
        private const val ASKS_HANDLED = "asks_handled"
        private const val REMINDERS = "reminders"
        private const val MAX_REMINDERS = 50
        private const val MAX_HANDLED = 200
        private const val STORY_ON = "story_on"
        private const val STORY = "story"
        private const val STORY_AT = "story_at"
        private const val STORY_BASIS = "story_basis"
        private const val NAME = "atom4_today"
        private const val BRIEF_ON = "brief_on"
        private const val BRIEF_MINUTE = "brief_minute"
        private const val SEEN_AT = "seen_at"
        private const val WIDGETS_ON = "widgets_on"
        const val DEFAULT_BRIEF_MINUTE = 8 * 60
    }
}

/**
 * Reads what Today shows from the phone: today's calendar, the notification history, missed calls and ATOM's own
 * scheduled tasks. Each source is read only when its permission is already granted, once per call, on an I/O
 * thread; nothing is sent anywhere.
 */
object TodaySource {
    private const val DAY_MS = 24 * 3_600_000L

    /** Debug builds only: sample data for screenshots (set through the e2e hook); null reads the phone. */
    @Volatile
    var sample: ((now: Long) -> TodayInputs)? = null

    suspend fun inputs(context: Context, seenAt: Long = TodayPrefs(context).seenAt): TodayInputs = withContext(Dispatchers.IO) {
        val app = context.applicationContext
        val now = System.currentTimeMillis()
        sample?.let { return@withContext it(now).copy(seenAt = seenAt, bookingsHandled = TodayPrefs(app).bookingsHandled.toSet(), asksHandled = TodayPrefs(app).asksHandled.toSet()) }
        val zone = ZoneId.systemDefault()
        val snapshot = runCatching { Automations.snapshot(app) }.getOrNull()
        val names = snapshot?.tasks.orEmpty().associate { it.id to it.name }
        TodayInputs(
            now = now,
            zone = zone,
            events = if (granted(app, Manifest.permission.READ_CALENDAR)) runCatching { events(app, now, zone) }.getOrDefault(emptyList()) else null,
            notices = if (Notifications.accessGranted(app)) runCatching { notices(app, now) }.getOrDefault(emptyList()) else null,
            lastOpened = if (HomeSuggestionsSource.usageGranted(app)) runCatching { lastOpened(app, now) }.getOrDefault(emptyMap()) else emptyMap(),
            activeKeys = runCatching { AtomNotificationListener.instance?.activeNotifications?.map { it.key }?.toSet() }.getOrNull(),
            calls = if (granted(app, Manifest.permission.READ_CALL_LOG)) runCatching { calls(app, now, zone) }.getOrDefault(emptyList()) else null,
            tasks = snapshot?.tasks.orEmpty().filter { it.enabled }.mapNotNull { t -> t.nextRunAt?.let { UpcomingTask(t.id, t.name, it) } },
            nextAlarm = runCatching { app.getSystemService(AlarmManager::class.java)?.nextAlarmClock?.triggerTime }.getOrNull(),
            finished = snapshot?.taskRuns.orEmpty().mapNotNull { r ->
                val ended = r.endedAt ?: return@mapNotNull null
                val failed = when (r.status) {
                    RunStatus.Succeeded, RunStatus.Unchanged -> false
                    RunStatus.Failed, RunStatus.TimedOut -> true
                    else -> return@mapNotNull null
                }
                FinishedRun(r.taskId, names[r.taskId] ?: "Scheduled task", ended, failed, r.summary, r.conversationId)
            },
            seenAt = seenAt,
            bookingsHandled = TodayPrefs(app).bookingsHandled.toSet(),
            asksHandled = TodayPrefs(app).asksHandled.toSet(),
            monthFirst = monthFirst(),
        )
    }

    /** The phone reads 03/04 as March 4: US style dates. */
    private fun monthFirst(): Boolean = java.util.Locale.getDefault().country in setOf("US", "PH", "FM", "MH", "PW")

    suspend fun model(context: Context, seenAt: Long = TodayPrefs(context).seenAt): Pair<TodayInputs, TodayModel> {
        val i = inputs(context, seenAt)
        val m = TodayBuilder.build(i, Otp::extract)
        if (m.bookings.isEmpty()) return i to m
        // A booking the calendar already holds (some mail apps add flights themselves) is not offered again.
        val app = context.applicationContext
        val calendarOn = granted(app, Manifest.permission.READ_CALENDAR)
        val fresh = withContext(Dispatchers.IO) {
            m.bookings.filterNot { b -> calendarOn && runCatching { inCalendar(app, b, i.zone) }.getOrDefault(false) }
        }
        return i to m.copy(bookings = fresh)
    }

    /** An event on the booking's day that starts within half an hour of it, or shares a word of its title. */
    private fun inCalendar(context: Context, b: Booking, zone: ZoneId): Boolean {
        val day = Instant.ofEpochMilli(b.start).atZone(zone).toLocalDate()
        val from = day.minusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
        val to = day.plusDays(2).atStartOfDay(zone).toInstant().toEpochMilli()
        val words = b.title.lowercase().split(Regex("[^\\p{L}\\p{N}]+")).filter { it.length >= 4 }.toSet()
        val uri = CalendarContract.Instances.CONTENT_URI.buildUpon().appendPath(from.toString()).appendPath(to.toString()).build()
        return context.contentResolver.query(
            uri,
            arrayOf(CalendarContract.Instances.TITLE, CalendarContract.Instances.BEGIN, CalendarContract.Instances.ALL_DAY),
            null,
            null,
            null,
        )?.use { c ->
            var hit = false
            while (!hit && c.moveToNext()) {
                val begin = c.getLong(1)
                val sameDay = if (c.getInt(2) == 1) {
                    Instant.ofEpochMilli(begin).atZone(java.time.ZoneOffset.UTC).toLocalDate() == day
                } else {
                    Instant.ofEpochMilli(begin).atZone(zone).toLocalDate() == day
                }
                if (!sameDay) continue
                val title = c.getString(0).orEmpty().lowercase()
                hit = (!b.allDay && kotlin.math.abs(begin - b.start) <= 30 * 60_000L) || words.any { it in title }
            }
            hit
        } ?: false
    }

    fun use24h(context: Context): Boolean = android.text.format.DateFormat.is24HourFormat(context)

    private fun granted(context: Context, permission: String) =
        context.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED

    /** Today's instances, with a day of margin each side so all-day events (stored in UTC) are never cut off. */
    private fun events(context: Context, now: Long, zone: ZoneId): List<CalendarEvent> {
        val day = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
        val from = day.minusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
        val to = day.plusDays(2).atStartOfDay(zone).toInstant().toEpochMilli()
        val uri = CalendarContract.Instances.CONTENT_URI.buildUpon().appendPath(from.toString()).appendPath(to.toString()).build()
        return context.contentResolver.query(
            uri,
            arrayOf(
                CalendarContract.Instances.EVENT_ID, CalendarContract.Instances.TITLE, CalendarContract.Instances.BEGIN,
                CalendarContract.Instances.END, CalendarContract.Instances.ALL_DAY, CalendarContract.Instances.EVENT_LOCATION,
            ),
            "${CalendarContract.Instances.VISIBLE} = 1 AND ${CalendarContract.Instances.SELF_ATTENDEE_STATUS} != ${CalendarContract.Attendees.ATTENDEE_STATUS_DECLINED}",
            null,
            "${CalendarContract.Instances.BEGIN} ASC",
        )?.use { c ->
            buildList {
                while (c.moveToNext() && size < 200) {
                    add(CalendarEvent(c.getLong(0), c.getString(1).orEmpty(), c.getLong(2), c.getLong(3), c.getInt(4) == 1, c.getString(5)))
                }
            }
        }.orEmpty()
    }

    private fun notices(context: Context, now: Long): List<ChatNotice> {
        val (rows, _) = Notifications.history(context).search(null, null, now - DAY_MS, 0, 500)
        // A one-time code is noise in the day's summary and never needs to reach the model from here.
        return rows.map {
            val (title, text) = Otp.redactAll(it.title, it.text)
            ChatNotice(it.key, it.postedAt, it.packageName, it.appLabel, title, text, it.conversation, it.category)
        }
    }

    /** When each app was last on screen over the last two days (usage access). */
    private fun lastOpened(context: Context, now: Long): Map<String, Long> {
        val usm = context.getSystemService(UsageStatsManager::class.java) ?: return emptyMap()
        val out = HashMap<String, Long>()
        usm.queryUsageStats(UsageStatsManager.INTERVAL_DAILY, now - 2 * DAY_MS, now).orEmpty().forEach { s ->
            val seen = s.lastTimeVisible
            if (seen > 0 && seen > (out[s.packageName] ?: 0L)) out[s.packageName] = seen
        }
        return out
    }

    private fun calls(context: Context, now: Long, zone: ZoneId): List<MissedCall> {
        val start = Instant.ofEpochMilli(now).atZone(zone).toLocalDate().atStartOfDay(zone).toInstant().toEpochMilli()
        return context.contentResolver.query(
            CallLog.Calls.CONTENT_URI,
            arrayOf(CallLog.Calls.NUMBER, CallLog.Calls.CACHED_NAME, CallLog.Calls.DATE),
            "${CallLog.Calls.TYPE} = ${CallLog.Calls.MISSED_TYPE} AND ${CallLog.Calls.DATE} >= ?",
            arrayOf(start.toString()),
            "${CallLog.Calls.DATE} DESC",
        )?.use { c ->
            buildList {
                while (c.moveToNext() && size < 50) add(MissedCall(c.getString(0).orEmpty(), c.getString(1), c.getLong(2)))
            }
        }.orEmpty()
    }
}
