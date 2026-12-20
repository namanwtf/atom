package atom.ui.feature

import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Where ATOM is about to tap, so the run overlay can show it: the screen tools aim here just before a tap, the overlay
 * draws a small pointer that moves to the element and circles it. Nothing listens while no run operates the phone:
 * then [aimAt] returns at once and nothing is kept, drawn or waited for.
 */
object TapPointer {
    /** The element's bounds in screen pixels and its text, if any. [seq] tells two aims at the same place apart. */
    data class Aim(val left: Int, val top: Int, val right: Int, val bottom: Int, val label: String?, val seq: Long) {
        val centerX: Int get() = (left + right) / 2
        val centerY: Int get() = (top + bottom) / 2
    }

    private val _aim = MutableStateFlow<Aim?>(null)

    /** The latest aim while the overlay listens; null otherwise. */
    val aim: StateFlow<Aim?> = _aim.asStateFlow()

    @Volatile
    private var leadMs = 0L
    private var seq = 0L

    /** How many aims were shown since the app started (for the end-to-end checks). */
    val aims: Long get() = synchronized(this) { seq }

    /** True while the overlay can draw the pointer (a run is operating the phone and overlays are allowed). */
    val listening: Boolean get() = leadMs > 0

    /**
     * The overlay starts (with how long a tap should wait for the pointer to arrive, shorter under "Remove
     * animations") or stops listening ([lead] 0), which also forgets the last aim.
     */
    fun listen(lead: Long) {
        leadMs = lead.coerceAtLeast(0)
        if (leadMs == 0L) _aim.value = null
    }

    /** Shows the pointer on the element and waits until it got there; no-op while nobody listens. */
    suspend fun aimAt(left: Int, top: Int, right: Int, bottom: Int, label: String?) {
        // A spoken request does not wait for the pointer's glide: it shows where ATOM taps, barely pausing.
        val lead = if (PhonePace.quick) minOf(leadMs, QUICK_LEAD_MS) else leadMs
        if (lead <= 0) return
        _aim.value = Aim(left, top, right, bottom, label?.trim()?.takeIf { it.isNotEmpty() }, synchronized(this) { ++seq })
        delay(lead)
    }

    private const val QUICK_LEAD_MS = 120L
}
