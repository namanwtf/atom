package atom.device

import android.Manifest
import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.os.SystemClock
import android.provider.Settings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Turns phone control back on after Android switched it off (an app update, a crash, a battery saver), so a
 * task does not stop at "phone control is off". Only when the user had it on before: a service the user never
 * enabled is never switched on behind their back.
 *
 * Two ways in, cheapest first: the secure-settings permission (granted once over Shizuku or root, then no shell
 * is needed again), or a Shizuku / root shell writing the same two settings.
 */
object AccessibilityRestore {
    private const val PREFS = "atom4_a11y_restore"
    private const val KEY_WAS_ON = "was_on"
    private const val RETRY_AFTER_MS = 30_000L
    private const val CONNECT_WAIT_MS = 5_000L

    enum class Outcome { AlreadyOn, Restored, NotAllowed, NeverOn, Failed }

    private val mutex = Mutex()

    @Volatile
    private var app: Context? = null

    @Volatile
    private var lastFailAt = 0L

    internal fun remember(context: Context) {
        if (app == null) app = context.applicationContext
    }

    /** Called when the service connects: from now on a lost connection is worth restoring. */
    internal fun markOn(context: Context) {
        remember(context)
        prefs(context).edit().putBoolean(KEY_WAS_ON, true).apply()
    }

    /** ATOM itself is rewriting the setting (a restore): the service letting go then is not the user's doing. */
    @Volatile
    private var rewriting = false

    /**
     * The service let go while ATOM was running. If it is no longer switched on in Android's settings, the user
     * switched it off (in Settings, a shortcut or another app): it is never switched back on behind their back, until
     * they turn it on again. When Android itself drops it (an update, a crash), ATOM is not running to see it, so
     * that case stays restorable.
     */
    internal fun noteUnbound(context: Context) {
        if (rewriting) return
        val ours = ComponentName(context, AtomAccessibilityService::class.java).flattenToString()
        val current = runCatching {
            Settings.Secure.getString(context.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES)
        }.getOrNull()
        val listed = servicesWithout(current, ours).size != splitServices(current).size
        if (!listed) prefs(context).edit().putBoolean(KEY_WAS_ON, false).apply()
    }

    /** True when ATOM can switch phone control on by itself, without the user opening settings. */
    fun canRestore(context: Context): Boolean =
        hasSecureSettings(context) || Shells.currentTier() != ShellTier.App

    /** Before a screen step the user asked for: the context the device module last saw. */
    suspend fun restoreIfLost(): Outcome = app?.let { restoreIfLost(it) } ?: Outcome.Failed

    /**
     * Restores phone control when it was on before and is now off or not bound. Waits a few seconds for the
     * system to bind the service. Repeated failures are not retried for [RETRY_AFTER_MS].
     *
     * With [onlyIfListed] (app start, nobody asked for a phone task) only a service that is still switched on in
     * Android's settings but not running is repaired. One the user switched off is never restored ([noteUnbound]).
     */
    suspend fun restoreIfLost(context: Context, onlyIfListed: Boolean = false): Outcome = mutex.withLock {
        remember(context)
        if (Accessibility.service != null) return@withLock Outcome.AlreadyOn
        if (!prefs(context).getBoolean(KEY_WAS_ON, false)) return@withLock Outcome.NeverOn
        if (SystemClock.elapsedRealtime() - lastFailAt < RETRY_AFTER_MS) return@withLock Outcome.Failed
        val ours = ComponentName(context, AtomAccessibilityService::class.java).flattenToString()
        val current = withContext(Dispatchers.IO) {
            Settings.Secure.getString(context.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES)
        }
        val others = servicesWithout(current, ours)
        // Listed but not bound: the system lost it. Writing the list without us and then with us rebinds it.
        val listed = others.size != splitServices(current).size
        if (onlyIfListed && !listed) return@withLock Outcome.NotAllowed
        rewriting = true
        val bound = try {
            val wrote = write(context, others, ours, listed)
            if (!wrote) {
                lastFailAt = SystemClock.elapsedRealtime()
                return@withLock if (canRestore(context)) Outcome.Failed else Outcome.NotAllowed
            }
            withTimeoutOrNull(CONNECT_WAIT_MS) { Accessibility.connected.first { it } } == true
        } finally {
            rewriting = false
        }
        if (!bound) lastFailAt = SystemClock.elapsedRealtime()
        if (bound) Outcome.Restored else Outcome.Failed
    }

    private suspend fun write(context: Context, others: List<String>, ours: String, rebind: Boolean): Boolean {
        val withUs = (others + ours).joinToString(":")
        if (hasSecureSettings(context)) {
            val ok = withContext(Dispatchers.IO) {
                runCatching {
                    val cr = context.contentResolver
                    if (rebind) Settings.Secure.putString(cr, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES, others.joinToString(":"))
                    Settings.Secure.putString(cr, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES, withUs) &&
                        Settings.Secure.putString(cr, Settings.Secure.ACCESSIBILITY_ENABLED, "1")
                }.getOrDefault(false)
            }
            if (ok) return true
        }
        if (Shells.currentTier() == ShellTier.App) return false
        val shell = runCatching { Shells.detect(context, probeRoot = false) }.getOrNull() ?: return false
        if (shell.tier == ShellTier.App) return false
        val commands = buildList {
            if (rebind) add(putCommand(others.joinToString(":")))
            add(putCommand(withUs))
            add("settings put secure accessibility_enabled 1")
        }
        val result = runCatching { shell.run(commands.joinToString(" && "), timeoutMs = 10_000) }.getOrNull()
        if (result?.ok != true) return false
        // Once granted, later restores need no shell at all (and work while Shizuku is stopped).
        runCatching {
            shell.run("pm grant ${shellQuote(context.packageName)} ${Manifest.permission.WRITE_SECURE_SETTINGS}", timeoutMs = 10_000)
        }
        return true
    }

    private fun putCommand(list: String): String =
        if (list.isEmpty()) "settings delete secure enabled_accessibility_services"
        else "settings put secure enabled_accessibility_services ${shellQuote(list)}"

    private fun hasSecureSettings(context: Context): Boolean =
        context.checkSelfPermission(Manifest.permission.WRITE_SECURE_SETTINGS) == PackageManager.PERMISSION_GRANTED

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    internal fun splitServices(value: String?): List<String> =
        value.orEmpty().split(':').map { it.trim() }.filter { it.isNotEmpty() }

    /** The enabled list without ATOM's own entry, in either spelling (short or full class name). */
    internal fun servicesWithout(value: String?, ours: String): List<String> {
        val target = ComponentName.unflattenFromString(ours)
        return splitServices(value).filterNot { entry ->
            entry == ours || (target != null && ComponentName.unflattenFromString(entry) == target)
        }
    }

    internal fun shellQuote(s: String): String = "'" + s.replace("'", "'\\''") + "'"
}
