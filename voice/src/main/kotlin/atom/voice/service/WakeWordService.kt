package atom.voice.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.drawable.Icon
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.util.Log
import atom.voice.R
import atom.voice.VoiceCommand
import atom.voice.Wake
import atom.voice.WakePresenter
import atom.voice.WakeState
import atom.voice.assist.AssistLaunch
import atom.voice.audio.TriggerDebouncer
import atom.voice.engine.WakeListener
import atom.voice.engine.WakeModelCache
import atom.voice.policy.ListenDecision
import atom.voice.policy.ListeningPolicy
import atom.voice.speech.Speech

/**
 * Opt-in "Hey Atom" foreground service (type microphone).
 *
 * The service stays in the foreground while enabled, even when paused: Android grants microphone access to a
 * background app only through a microphone FGS that was started while the app was visible, so stopping it on
 * pause would make resuming impossible. While paused it holds no AudioRecord, no thread and no wake lock; it only
 * has system callbacks registered. The wake-word models are loaded by the first listening session and kept (in
 * memory only, nothing runs) until the service ends, so resuming does not read and prepare them again.
 */
class WakeWordService : Service() {

    internal companion object {
        const val ACTION_STOP = "atom.voice.action.STOP_WAKE_WORD"
        const val ACTION_PAUSE_HOUR = "atom.voice.action.PAUSE_WAKE_WORD_HOUR"
        const val ACTION_RESUME = "atom.voice.action.RESUME_WAKE_WORD"
        internal const val PAUSE_MS = 60 * 60 * 1000L
        private const val CHANNEL_ID = "atom_wake_word"
        private const val NOTIFICATION_ID = 0x41704d // "ApM"
        private const val TAG = "AtomWake"

        /** Waits before re-opening the microphone after a failed open: quick at first, then every half minute. */
        private val MIC_RETRY_MS = longArrayOf(2_000, 5_000, 15_000, 30_000)
    }

    private val handler = Handler(Looper.getMainLooper())
    // One frame at or above the bar fires: the rule the model was calibrated and tested with. Requiring two frames
    // in a row dropped short or quieter "Hey ATOM"s whose score peaked for a single 80 ms frame.
    private val debouncer = TriggerDebouncer(consecutive = 1)
    private val models = WakeModelCache(load = { Wake.loadModels() }, onLoaded = { Log.i(TAG, "Wake-word models loaded") })
    private lateinit var monitor: DeviceMonitor
    private lateinit var capture: CommandCapture
    private var listener: WakeListener? = null
    private var inForeground = false
    private var shownState: WakeState? = null

    /** Failed microphone opens in a row; reset once listening works. */
    private var micRetries = 0
    private val retry = Runnable { evaluate() }

    /** The presenter showing the capture that runs now, if it took it. */
    private var shownBy: WakePresenter? = null

    private val listenerCallback = object : WakeListener.Callback {
        override fun onWakeWord() = onTriggered()
        override fun onMicUnavailable(reason: String) {
            listener = null
            setState(WakeState.Paused(reason))
            // Retried on the next device event (e.g. the recording callback), and on a short timer too: a failed open
            // often has no event after it, which left "Hey ATOM" deaf until the screen next turned off and on.
            val delay = MIC_RETRY_MS[micRetries.coerceAtMost(MIC_RETRY_MS.lastIndex)]
            micRetries++
            handler.removeCallbacks(retry)
            handler.postDelayed(retry, delay)
        }
        override fun onFatal(reason: String) {
            listener = null
            fail(WakeState.Unavailable(reason))
        }
    }

    override fun onCreate() {
        super.onCreate()
        Wake.service = this
        monitor = DeviceMonitor(this, handler) { evaluate() }
        capture = CommandCapture(this, handler)
        createChannel()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            shutdown()
            Wake.publish(WakeState.Off)
            // The notification's "Turn off" is the user's choice: saved, so opening ATOM does not turn it back on.
            Wake.onUserTurnedOff()
            return START_NOT_STICKY
        }
        // "Pause for 1 hour" and "Listen now" from the notification: saved, so a restart of ATOM keeps the pause.
        when (intent?.action) {
            ACTION_PAUSE_HOUR -> Wake.pauseForAnHour()
            ACTION_RESUME -> Wake.listenNow()
        }
        if (!inForeground) {
            try {
                startForeground(NOTIFICATION_ID, buildNotification(WakeState.Listening), ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
                inForeground = true
            } catch (e: RuntimeException) { // SecurityException / ForegroundServiceStartNotAllowedException
                fail(WakeState.Unavailable(Wake.REASON_BACKGROUND_START))
                return START_NOT_STICKY
            }
            monitor.start()
        }
        evaluate()
        // Not sticky: a system restart would come from the background, where a microphone FGS may not start.
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        handler.removeCallbacks(retry)
        handler.removeCallbacks(pauseOver)
        stopListening()
        models.close()
        endShownCapture()
        capture.cancel()
        if (::monitor.isInitialized) monitor.stop()
        if (Wake.service === this) Wake.service = null
        if (Wake.state.value !is WakeState.Unavailable) Wake.publish(WakeState.Off)
        super.onDestroy()
    }

    internal fun onPolicyChanged() {
        debouncer.threshold = Wake.threshold()
        evaluate()
    }

    internal fun shutdown() {
        stopListening()
        endShownCapture()
        capture.cancel()
        monitor.stop()
        stopForeground(STOP_FOREGROUND_REMOVE)
        inForeground = false
        stopSelf()
    }

    private fun fail(state: WakeState.Unavailable) {
        Wake.publish(state)
        shutdown()
    }

    private val pauseOver = Runnable { evaluate() }

    /** The single decision point; runs on every relevant system event, and once when a user's pause ends. */
    private fun evaluate() {
        if (!inForeground || capture.isActive) return
        debouncer.threshold = Wake.threshold()
        handler.removeCallbacks(pauseOver)
        val pauseLeft = Speech.config.value.wakePausedUntil - System.currentTimeMillis()
        // One timed check when the user's pause ends (the only timer here; at most one an hour).
        if (pauseLeft > 0) handler.postDelayed(pauseOver, pauseLeft + 1_000)
        val conditions = monitor.conditions(ownSessionId = listener?.audioSessionId ?: 0, ignoreMic = false)
            .copy(ownVoice = Wake.ownVoiceActive, pausedByUser = pauseLeft > 0)
        when (val decision = ListeningPolicy.decide(conditions, Wake.policy)) {
            ListenDecision.Listen -> {
                if (listener == null) {
                    listener = WakeListener(applicationContext, debouncer, models, handler, listenerCallback).also { it.start() }
                }
                handler.removeCallbacks(retry)
                setState(WakeState.Listening)
            }
            is ListenDecision.Pause -> {
                handler.removeCallbacks(retry)
                micRetries = 0
                stopListening()
                setState(WakeState.Paused(decision.reason))
            }
        }
    }

    /** A new listening session, so it takes the voice the user just taught or forgot. Main thread. */
    internal fun restartListener() {
        if (listener == null) return
        stopListening()
        evaluate()
    }

    /** ATOM's own capture started or ended (see [Wake.ownVoiceStarted]). Main thread. */
    internal fun onOwnVoiceChanged() = evaluate()

    private fun stopListening() {
        listener?.stop()
        listener = null
    }

    private fun onTriggered() {
        listener = null // the listener already released the mic and the models before posting this
        micRetries = 0
        if (!inForeground) return
        haptic()
        // The overlay shows the capture when it can (permission granted, phone unlocked); otherwise the command
        // opens the app as before.
        val presenter = Wake.presenter?.takeIf { p -> runCatching { p.onWake() }.getOrDefault(false) }
        startCapture(presenter)
    }

    /** The presenter's mic button: a new capture without the wake word, shown by the presenter. */
    internal fun listenAgain(): Boolean {
        if (!inForeground || capture.isActive) return false
        val presenter = Wake.presenter ?: return false
        stopListening() // the wake-word listener gives the microphone to the capture, as after the wake word
        startCapture(presenter)
        return true
    }

    private fun startCapture(presenter: WakePresenter?) {
        shownBy = presenter
        val progress = presenter?.let { p ->
            object : CommandCapture.Progress {
                override fun onLevel(level: Float) {
                    runCatching { p.onLevel(level) }
                }

                override fun onPartial(text: String) {
                    runCatching { p.onPartial(text) }
                }
            }
        }
        capture.start(progress) { text ->
            shownBy = null
            when {
                text == null -> if (presenter != null) runCatching { presenter.onMissed() }
                atom.voice.live.Live.isStartCommand(text) && openLive(presenter) -> Unit
                presenter != null && runCatching { presenter.onCommand(text) }.getOrDefault(false) -> Unit
                else -> Wake.emit(VoiceCommand(text, fromWakeWord = true))
            }
            evaluate()
        }
    }

    /** "Go live": the Live screen opens and starts a session; the "Hey ATOM" panel closes. */
    private fun openLive(presenter: WakePresenter?): Boolean {
        if (atom.voice.live.Live.running) return false
        val intent = atom.voice.live.Live.host?.startIntent(this) ?: return false
        if (runCatching { startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }.isFailure) return false
        if (presenter != null) runCatching { presenter.onStopped() }
        return true
    }

    /** The presenter's cancel (its X, Back or a tap outside): no command, back to listening for the wake word. */
    internal fun cancelCapture() {
        if (!capture.isActive) return
        shownBy = null
        capture.cancel()
        evaluate()
    }

    /** Tells the presenter that the capture it shows ends now without a result (service stopping). */
    private fun endShownCapture() {
        val presenter = shownBy ?: return
        shownBy = null
        runCatching { presenter.onStopped() }
    }

    private fun haptic() {
        val vibrator = if (Build.VERSION.SDK_INT >= 31) {
            getSystemService(VibratorManager::class.java)?.defaultVibrator
        } else {
            getSystemService(Vibrator::class.java)
        }
        runCatching { vibrator?.vibrate(VibrationEffect.createPredefined(VibrationEffect.EFFECT_TICK)) }
    }

    private fun setState(state: WakeState) {
        Wake.publish(state)
        if (state != shownState && inForeground) {
            shownState = state
            getSystemService(NotificationManager::class.java)?.notify(NOTIFICATION_ID, buildNotification(state))
        }
    }

    private fun createChannel() {
        val channel = NotificationChannel(CHANNEL_ID, getString(R.string.atom_voice_channel_name), NotificationManager.IMPORTANCE_LOW).apply {
            description = getString(R.string.atom_voice_channel_description)
            setSound(null, null)
            enableVibration(false)
            enableLights(false)
            setShowBadge(false)
        }
        getSystemService(NotificationManager::class.java)?.createNotificationChannel(channel)
    }

    private fun buildNotification(state: WakeState): Notification {
        val text = when (state) {
            is WakeState.Paused -> getString(R.string.atom_voice_paused, state.reason)
            else -> getString(R.string.atom_voice_listening)
        }
        val stop = PendingIntent.getService(
            this, 1, Intent(this, WakeWordService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val userPaused = state is WakeState.Paused && state.reason == ListeningPolicy.REASON_USER_PAUSE
        val pause = PendingIntent.getService(
            this, 2, Intent(this, WakeWordService::class.java).setAction(if (userPaused) ACTION_RESUME else ACTION_PAUSE_HOUR),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val builder = Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(atom.ui.R.drawable.ic_stat_atom)
            .setLargeIcon(atom.ui.theme.NotificationArt.largeIcon(this))
            .setColor(android.graphics.Color.BLACK)
            .setContentTitle(getString(R.string.atom_voice_title))
            .setContentText(text)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            .setCategory(Notification.CATEGORY_SERVICE)
            .addAction(
                Notification.Action.Builder(
                    Icon.createWithResource(this, android.R.drawable.ic_menu_close_clear_cancel),
                    getString(R.string.atom_voice_turn_off), stop,
                ).build(),
            )
            .addAction(
                Notification.Action.Builder(
                    Icon.createWithResource(this, if (userPaused) android.R.drawable.ic_media_play else android.R.drawable.ic_media_pause),
                    getString(if (userPaused) R.string.atom_voice_resume else R.string.atom_voice_pause_hour), pause,
                ).build(),
            )
        AssistLaunch.intent(this, fromAssist = false)?.let {
            builder.setContentIntent(PendingIntent.getActivity(this, 0, it, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
        }
        return builder.build()
    }
}
