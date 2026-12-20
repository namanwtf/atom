package atom.voice.live

import android.app.Notification
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.drawable.Icon
import android.os.IBinder
import atom.voice.R
import atom.voice.notify.AssistantVoiceNotice
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * Keeps the microphone allowed while a live session runs (Android only lets a visible app or a microphone
 * foreground service record), with a notification that says so and can stop it. Exists only during a session.
 */
class LiveService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var job: Job? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            Live.stop()
            if (job == null) stopSelf()
            return START_NOT_STICKY
        }
        if (job != null) return START_NOT_STICKY
        AssistantVoiceNotice.ensureChannel(this)
        try {
            startForeground(NOTIFICATION_ID, notification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
        } catch (e: RuntimeException) { // started from the background, or the microphone permission is missing
            Live.set(LiveState.Ended(LiveEnd.NoMic))
            stopSelf()
            return START_NOT_STICKY
        }
        val host = Live.host
        if (host == null) {
            Live.set(LiveState.Ended(LiveEnd.Failed, "not ready"))
            stopSelf()
            return START_NOT_STICKY
        }
        job = scope.launch {
            // A session nobody uses lets go of the microphone after a while instead of running to its limit.
            val quiet = launch {
                LiveIdle.awaitQuiet(Live.state)
                Live.end(LiveEnd.Quiet)
            }
            val result = try {
                // The model the user chose decides: Gemini talks in real time with its own voice model; any other
                // model (or on-device) works through ATOM's speech recognition and voice.
                // Without a key for it (a subscription sign-in, say), the real-time voice steps aside for ATOM's own.
                val realtime = Live.realtimeFor(runCatching { host.chatProvider() }.getOrNull())
                val first = realtime?.let { LiveSession(this@LiveService, host, it).run() }
                if (first == null || first.reason == LiveEnd.NoKey || first.reason == LiveEnd.NoModel) ChatLiveSession(this@LiveService).run()
                else first
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                LiveState.Ended(LiveEnd.Failed, e.javaClass.simpleName)
            }
            quiet.cancel()
            Live.set(result)
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        if (Live.running) Live.set(LiveState.Ended(LiveEnd.Stopped))
        scope.cancel()
        super.onDestroy()
    }

    private fun notification(): Notification {
        val stop = PendingIntent.getService(
            this, 1, Intent(this, LiveService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val builder = Notification.Builder(this, AssistantVoiceNotice.CHANNEL_ID)
            .setSmallIcon(atom.ui.R.drawable.ic_stat_atom)
            .setLargeIcon(atom.ui.theme.NotificationArt.largeIcon(this))
            .setColor(android.graphics.Color.BLACK)
            .setContentTitle(getString(R.string.live_notification_title))
            .setContentText(getString(R.string.live_notification_text))
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setUsesChronometer(true)
            .setCategory(Notification.CATEGORY_SERVICE)
            .addAction(
                Notification.Action.Builder(
                    Icon.createWithResource(this, android.R.drawable.ic_menu_close_clear_cancel),
                    getString(R.string.live_stop), stop,
                ).build(),
            )
        Live.host?.screenIntent(this)?.let {
            builder.setContentIntent(PendingIntent.getActivity(this, 0, it, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
        }
        return builder.build()
    }

    companion object {
        const val ACTION_STOP = "atom.voice.action.STOP_LIVE"
        private const val NOTIFICATION_ID = 0x41564c49 // "AVLI"
    }
}
