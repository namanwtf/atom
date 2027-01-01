package atom.ui.feature

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * "Show me how": the element the user should tap next, ringed on the real screen by the overlay while ATOM waits for
 * the user's own tap (the guide_step tool sets it, the overlay draws it). Touch always passes through to the app
 * underneath. [interrupt] ends the step at once when the user speaks, types or taps Stop, so ATOM can listen and plan
 * again.
 */
object GuideMarks {
    /**
     * One step: the element's bounds in screen pixels (none for a step with nothing to ring, "scroll down a little"),
     * what to say, the step's number in this guide, the element's text. [seq] tells two steps apart.
     */
    data class Mark(
        val left: Int,
        val top: Int,
        val right: Int,
        val bottom: Int,
        val caption: String,
        val step: Int,
        val label: String?,
        val seq: Long,
    ) {
        val hasTarget: Boolean get() = right > left && bottom > top
        val centerX: Int get() = (left + right) / 2
        val centerY: Int get() = (top + bottom) / 2
    }

    private val _mark = MutableStateFlow<Mark?>(null)

    /** The step on screen now, or null. */
    val mark: StateFlow<Mark?> = _mark.asStateFlow()

    private var seq = 0L
    private var waiter: CompletableDeferred<String?>? = null
    private var waiterSeq = 0L
    private var shownAt = 0L
    private var stepsTask: String? = null
    private var stepsCount = 0

    /** Counters since the app started, for the end-to-end checks. */
    @Volatile var shown: Long = 0
        private set

    @Volatile var stepsDone: Long = 0
        private set

    @Volatile var interrupted: Long = 0
        private set

    /** The last step shown (kept after it ends), for the end-to-end checks. */
    @Volatile var last: Mark? = null
        private set

    /** How the last step ended ("tapped", "moved", "interrupted", "timed out"), for the end-to-end checks. */
    @Volatile var lastEnd: String? = null
        private set

    /**
     * How long the last step took from the moment it ended (the user's tap seen, their words heard) until ATOM had the
     * next screen read and handed it on, in ms; for the end-to-end checks.
     */
    @Volatile var lastHandOffMs: Long = -1

    /** The number of the next step in the guide of task [taskId]; a new task starts at 1. */
    @Synchronized
    fun nextStep(taskId: String): Int {
        if (taskId != stepsTask) {
            stepsTask = taskId
            stepsCount = 0
        }
        return ++stepsCount
    }

    /**
     * Shows a step and returns what ends it early: it completes with what the user said (or null for Stop) when
     * [interrupt] is called. Any step still showing is ended first, as interrupted.
     */
    @Synchronized
    fun show(left: Int, top: Int, right: Int, bottom: Int, caption: String, step: Int, label: String?): Pair<Mark, CompletableDeferred<String?>> {
        waiter?.complete(null)
        val m = Mark(left, top, right, bottom, caption.trim(), step, label?.trim()?.takeIf { it.isNotEmpty() }, ++seq)
        val w = CompletableDeferred<String?>()
        waiter = w
        waiterSeq = m.seq
        shownAt = System.currentTimeMillis()
        last = m
        shown++
        _mark.value = m
        return m to w
    }

    /** Takes step [mark] off the screen; [end] says how it ended. A newer step is left alone. */
    @Synchronized
    fun clear(mark: Mark, end: String) {
        if (_mark.value?.seq == mark.seq) _mark.value = null
        if (last?.seq == mark.seq) lastEnd = end
        if (end == "tapped" || end == "moved") stepsDone++
        if (waiterSeq == mark.seq) waiter = null
    }

    /** True while a step waits for the user. */
    val waiting: Boolean get() = _mark.value != null

    /**
     * The user spoke, typed or tapped Stop: the step on screen ends at once ([said]: their words, when known). Returns
     * whether a step was waiting. [graceMs]: words heard this soon after the step came up are the end of the request
     * that asked for it (speech is written down a moment late), not a new one.
     */
    @Synchronized
    fun interrupt(said: String? = null, graceMs: Long = 0): Boolean {
        val w = waiter ?: return false
        if (w.isCompleted) return false
        if (graceMs > 0 && System.currentTimeMillis() - shownAt < graceMs) return false
        interrupted++
        w.complete(said?.trim()?.takeIf { it.isNotEmpty() })
        _mark.value = null
        return true
    }
}
