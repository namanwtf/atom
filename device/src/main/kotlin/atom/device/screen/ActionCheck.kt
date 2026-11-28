package atom.device.screen

import atom.core.tool.ActionOutcome

/**
 * Checking a screen action after it ran: a fingerprint of the screen before and after (windows, and the visible
 * nodes of the app in front with their text, state and bounds), and the one other way to try when nothing changed.
 * The decisions are plain functions so they are unit-tested; [UiController] does the reading.
 */
internal object ActionCheck {
    /** Ways to make one tap. */
    enum class TapWay { Click, Gesture }

    /** Order-sensitive hash of what is on screen. */
    class Signature {
        private var h = 1_125_899_906_842_597L

        fun add(v: Any?): Signature {
            h = 31 * h + (v?.hashCode() ?: 0)
            return this
        }

        val value: Long get() = h
    }

    /** What the check found. [changed] null: the screen could not be read before or after. */
    data class Seen(val changed: Boolean?, val events: Boolean) {
        /** The screen visibly reacted: its content changed, or (when it could not be read) events arrived. */
        val confirmed: Boolean get() = changed ?: events

        /**
         * Nothing at all happened: the content is the same and no window event arrived. Only then is a second way
         * tried, so an action that did something invisible (a background save) is never repeated.
         */
        val nothing: Boolean get() = changed == false && !events
    }

    fun seen(before: Long?, after: Long?, events: Boolean): Seen =
        Seen(if (before == null || after == null) null else before != after, events)

    /**
     * The second way to tap after [first] had no effect. An element is tapped the other way (a click action that an
     * app ignores often works as a real touch, and the reverse); a bare point is tapped again as a touch.
     */
    fun retryWay(first: TapWay, element: Boolean): TapWay = when {
        !element -> TapWay.Gesture
        first == TapWay.Click -> TapWay.Gesture
        else -> TapWay.Click
    }

    /** The element of the latest read whose box holds the point: clickable first, then the smallest. */
    fun elementAt(x: Int, y: Int, candidates: List<TapArea.Candidate>): TapArea.Candidate? = candidates
        .filter { !it.box.isEmpty && x >= it.box.left && x < it.box.right && y >= it.box.top && y < it.box.bottom }
        .minWithOrNull(compareBy<TapArea.Candidate> { if (it.clickable) 0 else 1 }.thenBy { it.box.width.toLong() * it.box.height })

    /** The words for an action that took a second try. */
    fun describeRetry(first: String, second: String, worked: Boolean): String =
        if (worked) "$first had no visible effect, so ATOM tried again $second, and that worked"
        else "$first, then $second; neither changed the screen"

    /** The outcome the action reports, and its first words ("Outcome: done." ...). */
    fun outcomeOf(seen: Seen): ActionOutcome = if (seen.confirmed) ActionOutcome.Confirmed else ActionOutcome.Unconfirmed
}

/**
 * Fault injection for the end-to-end tests only (debug builds' E2E hook sets it over adb; nothing else does). While
 * [missTaps] is above 0, each tap attempt is reported as made but not delivered, the way an app that ignores a click
 * behaves, and the count goes down by one. Always 0 in normal use.
 */
object ActionFaults {
    @Volatile
    var missTaps: Int = 0

    /** True when this attempt is to be dropped. */
    @Synchronized
    internal fun miss(): Boolean {
        if (missTaps <= 0) return false
        missTaps--
        return true
    }
}
