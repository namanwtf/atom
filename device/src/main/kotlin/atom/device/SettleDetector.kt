package atom.device

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withTimeoutOrNull

internal data class Settle(val settled: Boolean, val changed: Boolean)

/**
 * Event-driven "wait until the screen stops changing". The accessibility service calls [signal] for each
 * window event; [awaitSettle] suspends until a quiet gap with no events, capped at [maxMs]. No polling and
 * no fixed sleeps: a static screen returns after the first quiet window, a busy one after the cap.
 */
internal class SettleDetector(
    /** First quiet window, slightly longer because apps often take a beat before reacting to input. */
    private val initialQuietMs: Long = 500,
    private val quietMs: Long = 350,
    private val maxMs: Long = 3_000,
    /** Milliseconds on a monotonic clock; injectable for tests. */
    private val clock: () -> Long = { System.nanoTime() / 1_000_000 },
) {
    private val counter = MutableStateFlow(0L)

    @Volatile
    private var lastSignalAt = Long.MIN_VALUE / 2

    /** Increments on every window event while a task is active; collectors wake only on real changes. */
    val events: StateFlow<Long> = counter.asStateFlow()

    fun signal() {
        lastSignalAt = clock()
        counter.update { it + 1 }
    }

    /**
     * Before an action: when the screen changed within the last quiet window (an app still loading, an animation),
     * waits until it is quiet, at most [capMs], so a change already under way is not taken for the action's effect.
     * Returns at once on a still screen. False when it was still changing at the cap.
     */
    suspend fun awaitQuietBefore(capMs: Long = 1_500): Boolean {
        if (clock() - lastSignalAt > quietMs) return true
        return withTimeoutOrNull(capMs) {
            var seen = counter.value
            while (true) {
                val next = withTimeoutOrNull(quietMs) { counter.first { it != seen } } ?: break
                seen = next
            }
            true
        } ?: false
    }

    /** True if the screen went quiet; false if it was still changing when the cap was hit. */
    suspend fun awaitSettle(): Boolean = awaitSettleDetailed().settled

    /** Also reports whether any window event arrived at all, i.e. whether the action visibly did something. */
    suspend fun awaitSettleDetailed(): Settle {
        val start = counter.value
        var seen = start
        var window = initialQuietMs
        val settled = withTimeoutOrNull(maxMs) {
            var quiet = false
            while (!quiet) {
                val next = withTimeoutOrNull(window) { counter.first { it != seen } }
                if (next == null) quiet = true else seen = next
                window = quietMs
            }
            true
        }
        return Settle(settled ?: false, counter.value != start)
    }
}
