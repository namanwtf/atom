package atom.voice

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** What "Hey ATOM" cost on one day: how long the microphone was open, and the processor time its listening took. */
data class WakeDay(val day: String, val listenMs: Long, val cpuMs: Long) {
    /** Adds a stretch measured on [today]; a new day starts from zero. */
    fun plus(today: String, listenMs: Long, cpuMs: Long): WakeDay {
        val base = if (day == today) this else WakeDay(today, 0, 0)
        return base.copy(listenMs = base.listenMs + listenMs.coerceAtLeast(0), cpuMs = base.cpuMs + cpuMs.coerceAtLeast(0))
    }

    /** This record as seen on [today]: zero when it is from another day. */
    fun on(today: String): WakeDay = if (day == today) this else WakeDay(today, 0, 0)
}

/**
 * Measured, not estimated: the listening thread adds how long it had the microphone open and its own processor time
 * (Debug.threadCpuTimeNanos) about once a minute and when it stops. Kept for today only, on this phone.
 */
object WakeUsage {
    private const val PREFS = "atom_wake_usage"
    private const val KEY_DAY = "day"
    private const val KEY_LISTEN = "listen_ms"
    private const val KEY_CPU = "cpu_ms"

    private val mutable = MutableStateFlow<WakeDay?>(null)

    /** Today's usage; null until first read. */
    val today: StateFlow<WakeDay?> = mutable.asStateFlow()

    internal fun todayKey(): String = java.time.LocalDate.now().toString()

    /** Reads today's usage (cheap; call from the screen that shows it). */
    fun refresh(context: Context): WakeDay = synchronized(this) {
        val day = load(context).on(todayKey())
        mutable.value = day
        day
    }

    internal fun add(context: Context, listenMs: Long, cpuMs: Long) {
        if (listenMs <= 0 && cpuMs <= 0) return
        synchronized(this) {
            val next = load(context).plus(todayKey(), listenMs, cpuMs)
            runCatching {
                context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                    .putString(KEY_DAY, next.day).putLong(KEY_LISTEN, next.listenMs).putLong(KEY_CPU, next.cpuMs).apply()
            }
            mutable.value = next
        }
    }

    private fun load(context: Context): WakeDay = runCatching {
        val p = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        WakeDay(p.getString(KEY_DAY, "") ?: "", p.getLong(KEY_LISTEN, 0), p.getLong(KEY_CPU, 0))
    }.getOrDefault(WakeDay("", 0, 0))

    /** "2 h 5 min", "12 min", "under a minute". */
    fun duration(ms: Long): String {
        val min = ms / 60_000
        return when {
            min < 1 -> "under a minute"
            min < 60 -> "$min min"
            min % 60 == 0L -> "${min / 60} h"
            else -> "${min / 60} h ${min % 60} min"
        }
    }

    /** Processor time reads in seconds while small: "8 s", "2 min 5 s". */
    fun cpu(ms: Long): String {
        val s = ms / 1_000
        return when {
            s < 1 -> "under a second"
            s < 60 -> "$s s"
            s % 60 == 0L -> "${s / 60} min"
            else -> "${s / 60} min ${s % 60} s"
        }
    }
}
