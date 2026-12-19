package atom.app.today

import android.Manifest
import android.app.AlarmManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import atom.app.R
import atom.app.ui.MainActivity
import java.time.ZoneId
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * The alarms Today may hold, all inexact (no exact-alarm permission): the morning brief at the user's time while it is
 * on, a non-waking one just after midnight while a widget exists, so the widget shows the new day, and the earliest
 * reminder from "Asked of you".
 * [TodayReceiver] is switched off while neither is wanted, so boot and clock changes never start ATOM for nothing.
 */
object TodayAlarms {
    const val ACTION_BRIEF = "atom.app.today.action.BRIEF"
    const val ACTION_DAY = "atom.app.today.action.DAY"
    const val ACTION_REMIND = "atom.app.today.action.REMIND"
    private const val REQ_BRIEF = 0x7D10
    private const val REQ_DAY = 0x7D11
    private const val REQ_REMIND = 0x7D12
    private const val REMIND_WINDOW_MS = 10 * 60_000L

    private fun pending(context: Context, action: String, code: Int): PendingIntent = PendingIntent.getBroadcast(
        context,
        code,
        Intent(context, TodayReceiver::class.java).setAction(action),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )

    /** Arms or cancels both alarms from the saved switches, and turns the receiver on or off to match. */
    fun sync(context: Context) {
        val app = context.applicationContext
        val prefs = TodayPrefs(app)
        val alarms = app.getSystemService(AlarmManager::class.java) ?: return
        val now = System.currentTimeMillis()
        val zone = ZoneId.systemDefault()
        val reminders = prefs.reminders
        val wanted = prefs.briefOn || prefs.widgetsOn || reminders.isNotEmpty()
        if (wanted) setReceiver(app, true)
        val brief = pending(app, ACTION_BRIEF, REQ_BRIEF)
        if (prefs.briefOn) {
            // Allowed while idle so the brief is not held until the user picks the phone up; still inexact.
            runCatching { alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, DailyTime.next(now, prefs.briefMinute, zone), brief) }
        } else {
            alarms.cancel(brief)
        }
        val day = pending(app, ACTION_DAY, REQ_DAY)
        if (prefs.widgetsOn) {
            // Not a wake-up alarm: the widget only needs the new day by the time the screen is next on.
            runCatching { alarms.set(AlarmManager.RTC, DailyTime.nextDay(now, zone), day) }
        } else {
            alarms.cancel(day)
        }
        val remind = pending(app, ACTION_REMIND, REQ_REMIND)
        val next = reminders.minOfOrNull { it.at }
        if (next != null) {
            // A window alarm needs no exact-alarm permission; ten minutes is the shortest window Android keeps.
            runCatching { alarms.setWindow(AlarmManager.RTC_WAKEUP, maxOf(next, now), REMIND_WINDOW_MS, remind) }
        } else {
            alarms.cancel(remind)
        }
        if (!wanted) setReceiver(app, false)
    }

    private fun setReceiver(context: Context, on: Boolean) {
        val state = if (on) PackageManager.COMPONENT_ENABLED_STATE_ENABLED else PackageManager.COMPONENT_ENABLED_STATE_DISABLED
        val name = ComponentName(context, TodayReceiver::class.java)
        runCatching {
            if (context.packageManager.getComponentEnabledSetting(name) != state) {
                context.packageManager.setComponentEnabledSetting(name, state, PackageManager.DONT_KILL_APP)
            }
        }
    }
}

/** The brief, day-change and reminder alarms, and boot, update and clock changes (re-arm). Disabled while Today needs no alarm. */
class TodayReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val app = context.applicationContext
        val pending = goAsync()
        scope.launch {
            try {
                when (intent.action) {
                    TodayAlarms.ACTION_BRIEF -> if (TodayPrefs(app).briefOn) runCatching { MorningBrief.post(app) }
                    TodayAlarms.ACTION_DAY -> TodayWidgets.refresh(app)
                    TodayAlarms.ACTION_REMIND -> TodayReminders.postDue(app, System.currentTimeMillis())
                    Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_MY_PACKAGE_REPLACED, Intent.ACTION_TIME_CHANGED, Intent.ACTION_TIMEZONE_CHANGED ->
                        TodayWidgets.refresh(app)
                }
                TodayAlarms.sync(app)
            } finally {
                pending.finish()
            }
        }
    }

    private companion object {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    }
}

/** The opt-in morning notification: counts from the same data as Today, no model call, works offline. */
object MorningBrief {
    const val CHANNEL = "today_brief"
    private const val ID = 0x7D20
    private const val REQ_OPEN = 0x7D21
    private const val REQ_BRIEF_ME = 0x7D22

    fun ensureChannel(context: Context) {
        val nm = context.getSystemService(NotificationManager::class.java) ?: return
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL, context.getString(R.string.today_brief_channel), NotificationManager.IMPORTANCE_DEFAULT).apply {
                description = context.getString(R.string.today_brief_channel_desc)
            },
        )
    }

    suspend fun post(context: Context) {
        val manager = NotificationManagerCompat.from(context)
        if (!manager.areNotificationsEnabled()) return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            return
        }
        ensureChannel(context)
        val (inputs, model) = TodaySource.model(context)
        val title = BriefText.title(model)
        val body = BriefText.body(model, inputs.now, inputs.zone, TodaySource.use24h(context))
        val open = PendingIntent.getActivity(
            context, REQ_OPEN, MainActivity.routeIntent(context, TodayRoutes.TODAY),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val briefMe = PendingIntent.getActivity(
            context, REQ_BRIEF_ME, atom.app.ui.chat.PromptActivity.intent(context, BriefText.PROMPT),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val n = base(context)
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setContentIntent(open)
            .setAutoCancel(true)
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            .addAction(0, context.getString(R.string.today_brief_me), briefMe)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            // The lock screen shows only "Your day is ready", never names, events or counts.
            .setPublicVersion(base(context).setContentTitle(context.getString(R.string.today_brief_public)).build())
            .build()
        try {
            manager.notify(ID, n)
        } catch (_: SecurityException) {
            // Permission revoked between the check and the call.
        }
    }

    private fun base(context: Context) = NotificationCompat.Builder(context, CHANNEL)
        .setSmallIcon(atom.ui.R.drawable.ic_stat_atom)
        .setLargeIcon(atom.ui.theme.NotificationArt.largeIcon(context))
        .setColor(android.graphics.Color.BLACK)
}
