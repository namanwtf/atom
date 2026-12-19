package atom.app.today

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import atom.app.R
import atom.app.ui.MainActivity

/** A reminder set from Today for something a person asked ([Ask]): posted once at [at], then forgotten. */
data class Reminder(
    val key: String,
    val at: Long,
    val person: String,
    val app: String,
    val packageName: String,
    val text: String,
)

/**
 * Reminders from Today's "Asked of you". They are kept sealed in [TodayPrefs], one inexact alarm stands for the
 * earliest ([TodayAlarms]), and each is a plain notification: no model, works offline. Tapping it opens the chat app.
 */
object TodayReminders {
    const val CHANNEL = "today_reminders"
    private const val ID_BASE = 0x7E0000
    private const val REQ_BASE = 0x7E0000

    fun set(context: Context, ask: Ask, at: Long) {
        val prefs = TodayPrefs(context)
        prefs.reminders = prefs.reminders.filter { it.key != ask.key } +
            Reminder(ask.key, at, ask.person, ask.app, ask.packageName, ask.text)
        TodayAlarms.sync(context)
    }

    fun cancel(context: Context, key: String) {
        val prefs = TodayPrefs(context)
        val left = prefs.reminders.filter { it.key != key }
        if (left.size == prefs.reminders.size) return
        prefs.reminders = left
        TodayAlarms.sync(context)
    }

    /** Reminder times by [Ask.key], for the Today screen. */
    fun times(context: Context): Map<String, Long> = TodayPrefs(context).reminders.associate { it.key to it.at }

    /** Posts every reminder that is due by [now] (a minute early counts) and forgets it. */
    fun postDue(context: Context, now: Long) {
        val prefs = TodayPrefs(context)
        val all = prefs.reminders
        val due = all.filter { it.at <= now + 60_000 }
        if (due.isEmpty()) return
        prefs.reminders = all - due.toSet()
        due.forEach { post(context, it) }
    }

    private fun post(context: Context, r: Reminder) {
        val manager = NotificationManagerCompat.from(context)
        if (!manager.areNotificationsEnabled()) return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            return
        }
        val nm = context.getSystemService(NotificationManager::class.java) ?: return
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL, context.getString(R.string.today_reminders_channel), NotificationManager.IMPORTANCE_HIGH).apply {
                description = context.getString(R.string.today_reminders_channel_desc)
            },
        )
        val slot = r.key.hashCode() and 0xffff
        val target = context.packageManager.getLaunchIntentForPackage(r.packageName)?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            ?: MainActivity.routeIntent(context, TodayRoutes.TODAY)
        val open = PendingIntent.getActivity(context, REQ_BASE + slot, target, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val title = context.getString(R.string.today_reminder_title, r.person)
        val body = context.getString(R.string.today_reminder_body, r.text, r.app)
        val n = base(context)
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setContentIntent(open)
            .setAutoCancel(true)
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            // The lock screen shows only "A reminder from ATOM", never who asked or what.
            .setPublicVersion(base(context).setContentTitle(context.getString(R.string.today_reminder_public)).build())
            .build()
        try {
            manager.notify(ID_BASE + slot, n)
        } catch (_: SecurityException) {
            // Permission revoked between the check and the call.
        }
    }

    private fun base(context: Context) = NotificationCompat.Builder(context, CHANNEL)
        .setSmallIcon(atom.ui.R.drawable.ic_stat_atom)
        .setLargeIcon(atom.ui.theme.NotificationArt.largeIcon(context))
        .setColor(android.graphics.Color.BLACK)
}
