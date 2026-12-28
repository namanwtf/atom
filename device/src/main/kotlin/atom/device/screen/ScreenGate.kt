package atom.device.screen

import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.PowerManager
import androidx.core.content.ContextCompat
import atom.ui.feature.ScreenWait
import atom.device.control.DeviceEnv
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume

/**
 * Screen actions need the screen on and unlocked: with the screen off or locked a tap lands on the lock screen
 * and a read sees nothing, so the agent would only spin. When the screen goes off mid-task, the next screen action
 * waits here instead: no polling, just the screen-on and user-present broadcasts while it waits, and
 * [ScreenWait] shows "Waiting for the screen to be unlocked". It goes on as soon as the user unlocks.
 */
internal object ScreenGate {
    /** How long one action waits before telling the agent the screen stayed locked. */
    const val WAIT_MS = 10 * 60 * 1000L

    const val LOCKED_TOO_LONG = atom.core.tool.PhoneScreen.LOCKED_TOO_LONG

    const val LOCKED_NOW = "The phone's screen is off or locked, so the screen cannot be read or used right now. " +
        "Try the screen action again; it waits for the user to unlock."

    /** Installs the gate the agent loop uses before screen tools. */
    fun install(context: Context) {
        val app = context.applicationContext
        atom.core.tool.PhoneScreen.gate = atom.core.tool.PhoneScreen.Gate { taskId -> await(app, taskId) }
    }

    fun usable(context: Context): Boolean {
        val power = context.getSystemService(PowerManager::class.java)
        val keyguard = context.getSystemService(KeyguardManager::class.java)
        return power?.isInteractive != false && keyguard?.isKeyguardLocked != true
    }

    /** The task that turned the screen off itself (press_key power), when it did, or null. */
    @Volatile
    private var offBy: Pair<String, Long>? = null

    /** Notes that task [taskId] turned the screen off itself; null when the screen is on again. */
    fun offByTask(taskId: String?) {
        offBy = taskId?.let { it to System.currentTimeMillis() }
    }

    /**
     * A task that turned the screen off itself and then needs it gets it back at once, rather than waiting up to ten
     * minutes for someone to press power: a small model sometimes presses power mid-task by mistake. Only within that
     * task and for [OWN_OFF_MS]; a phone with a lock still shows its lock screen, and the wait below goes on for the user.
     */
    private suspend fun wakeIfTurnedOffBy(context: Context, taskId: String) {
        val (task, at) = offBy ?: return
        offBy = null
        if (task != taskId || System.currentTimeMillis() - at > OWN_OFF_MS) return
        val power = context.getSystemService(PowerManager::class.java) ?: return
        if (power.isInteractive) return
        val woke = DeviceEnv(context).privileged()?.run("input keyevent KEYCODE_WAKEUP", 5_000)?.ok == true
        if (!woke) {
            @Suppress("DEPRECATION") // The only way for an app to turn the screen on; held for a moment only.
            runCatching {
                power.newWakeLock(PowerManager.SCREEN_BRIGHT_WAKE_LOCK or PowerManager.ACQUIRE_CAUSES_WAKEUP, "atom:screen-back")
                    .acquire(3_000)
            }
        }
        withTimeoutOrNull(3_000) { while (!power.isInteractive) delay(100) }
    }

    /** How long after a task turned the screen off its next screen step may turn it back on. */
    private const val OWN_OFF_MS = 10 * 60 * 1000L

    /** True at once when the screen is usable; otherwise waits (up to [WAIT_MS]) for it, marking [taskId] as waiting. */
    suspend fun await(context: Context, taskId: String): Boolean {
        if (usable(context)) return true
        wakeIfTurnedOffBy(context, taskId)
        if (usable(context)) return true
        val token = ScreenWait.begin(taskId)
        try {
            return withTimeoutOrNull(WAIT_MS) {
                suspendCancellableCoroutine { cont ->
                    val receiver = object : BroadcastReceiver() {
                        override fun onReceive(c: Context, intent: Intent) {
                            if (usable(context) && cont.isActive) {
                                runCatching { context.unregisterReceiver(this) }
                                cont.resume(true)
                            }
                        }
                    }
                    ContextCompat.registerReceiver(
                        context,
                        receiver,
                        IntentFilter().apply {
                            addAction(Intent.ACTION_SCREEN_ON)
                            addAction(Intent.ACTION_USER_PRESENT)
                        },
                        ContextCompat.RECEIVER_NOT_EXPORTED,
                    )
                    cont.invokeOnCancellation { runCatching { context.unregisterReceiver(receiver) } }
                    // It may have come back between the first check and the registration.
                    if (usable(context) && cont.isActive) {
                        runCatching { context.unregisterReceiver(receiver) }
                        cont.resume(true)
                    }
                }
            } ?: false
        } finally {
            ScreenWait.end(token)
        }
    }
}
