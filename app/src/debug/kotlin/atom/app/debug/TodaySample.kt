package atom.app.debug

import android.app.Activity
import android.content.res.Configuration
import android.os.Bundle
import android.widget.FrameLayout
import atom.app.today.CalendarEvent
import atom.app.today.ChatNotice
import atom.app.today.FinishedRun
import atom.app.today.MissedCall
import atom.app.today.TodayFormat
import atom.app.today.TodayInputs
import atom.app.today.TodayRows
import atom.app.today.TodaySource
import atom.app.today.TodayWidgets
import atom.app.today.UpcomingTask
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Debug builds only: clearly fake Today data for the screenshot pass (E2eProvider's `today_sample`), so the Today
 * screen, the home card and the widget can be photographed on an emulator with no calendar or chats.
 */
object TodaySample {
    private const val MIN = 60_000L

    fun inputs(now: Long): TodayInputs {
        val zone = ZoneId.systemDefault()
        val today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
        val allDayStart = today.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
        return TodayInputs(
            now = now,
            zone = zone,
            events = listOf(
                CalendarEvent(9001, "Sample: Mum's birthday", allDayStart, allDayStart + 24 * 60 * MIN, allDay = true),
                CalendarEvent(9002, "Sample: Team standup", now - 10 * MIN, now + 20 * MIN, allDay = false, location = "Video call"),
                CalendarEvent(9003, "Sample: Lunch with Sam", now + 90 * MIN, now + 150 * MIN, allDay = false, location = "Corner Café"),
                CalendarEvent(9004, "Sample: Design review", now + 200 * MIN, now + 260 * MIN, allDay = false),
                // Overlaps lunch by half an hour: Today shows the clash.
                CalendarEvent(9005, "Sample: Dentist", now + 120 * MIN, now + 180 * MIN, allDay = false),
            ),
            notices = listOf(
                ChatNotice("s1", now - 4 * MIN, "com.whatsapp", "WhatsApp", "Sam (sample)", "Are we still on for lunch?", category = "msg"),
                ChatNotice("s2", now - 6 * MIN, "com.whatsapp", "WhatsApp", "Sam (sample)", "I can book the table", category = "msg"),
                ChatNotice("s3", now - 25 * MIN, "org.telegram.messenger", "Telegram", "Lee", "Lee: Chapter 5 for Thursday", conversation = "Book club (sample)"),
                ChatNotice("s4", now - 70 * MIN, "com.google.android.apps.messaging", "Messages", "Priya (sample)", "Landed! See you at 7", category = "msg"),
                ChatNotice("s5", now - 12 * MIN, "com.transsion.sample.oa", "Transsioner", "Approval pending (sample)", "Purchase order 4411 from Ravi needs your approval today"),
                ChatNotice("s6", now - 40 * MIN, "com.transsion.sample.oa", "Transsioner", "Leave request (sample)", "Ravi asked for leave on Friday"),
                ChatNotice("s7", now - 55 * MIN, "com.google.android.gm", "Gmail", "Invoice December (sample)", "Your invoice from Acme is ready", category = "email"),
                ChatNotice("s8", now - 3 * MIN, "com.spotify.music", "Spotify", "Now playing", "Sample song", category = "transport"),
                ChatNotice("s10", now - 30 * MIN, "com.whatsapp", "WhatsApp", "Asha (sample)", "Can you send me the slides by 6 pm?", category = "msg"),
                ChatNotice("s9", now - 90 * MIN, "com.sample.bookings", "Bookings (sample)", "Table booked (sample)", "Your table for 2 at Lumen Bistro is booked for tomorrow at 8:00 pm"),
            ),
            calls = listOf(
                MissedCall("+15550100", "Mum (sample)", now - 35 * MIN),
                MissedCall("+15550100", "Mum (sample)", now - 50 * MIN),
            ),
            tasks = listOf(UpcomingTask("sample-task", "Sample: Morning news digest", now + 15 * 60 * MIN)),
            nextAlarm = now + 13 * 60 * MIN,
            finished = listOf(FinishedRun("sample-run", "Sample: Price watch", now - 20 * MIN, failed = false, summary = "No change", conversationId = null)),
        )
    }

    fun on(on: Boolean) {
        TodaySource.sample = if (on) ::inputs else null
    }
}

/**
 * Debug builds only: draws the "ATOM Today" widget's real RemoteViews in a plain window, so the screenshot pass can
 * photograph it in both themes without placing it on a launcher.
 */
class WidgetPreviewActivity : Activity() {
    private val scope = MainScope()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val night = (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
        val density = resources.displayMetrics.density
        val frame = FrameLayout(this).apply {
            setBackgroundColor(if (night) 0xFF22252B.toInt() else 0xFFDDE3EA.toInt())
            val side = (16 * density).toInt()
            setPadding(side, (160 * density).toInt(), side, 0)
        }
        setContentView(frame)
        scope.launch {
            val app = applicationContext
            val (inputs, model) = withContext(Dispatchers.IO) { TodaySource.model(app) }
            val rows = TodayRows.top(model, inputs.now, inputs.zone, TodaySource.use24h(app))
            val views = TodayWidgets.views(this@WidgetPreviewActivity, rows, TodayFormat.day(inputs.now, inputs.zone))
            val view = views.apply(this@WidgetPreviewActivity, frame)
            frame.addView(view, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, (190 * density).toInt()))
        }
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }
}
