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
     * One look at the apps on screen, for comparing before and after an action. [windows]: each app window by id
     * (not the status bar, the notification shade or ATOM's own), with what identifies it (type, title), never its
     * focus, layer or bounds, which change on their own while the shade closes or an app comes to the front.
     * [target]: the window whose content is compared, the one the tapped element is in (else the app in front), and
     * [content] the hash of its visible nodes; null when it could not be read. [onSystem]: the target is a system
     * window (the open shade), so the system's own events count for it.
     */
    data class Reading(val windows: Map<Int, Long>, val target: Int?, val content: Long?, val onSystem: Boolean = false)

    /**
     * Whether the apps visibly changed between [before] and [after] (read from the same [Reading.target]): a window
     * opened (a dialog, a menu, the keyboard, another app), the target window closed or changed, or its content
     * changed. A window that went away on its own (a starting window, a toast) is not the action's doing. Null when
     * the content could not be read on one side and no window says otherwise: an unreadable screen is never taken
     * for a change.
     */
    fun changed(before: Reading?, after: Reading?): Boolean? {
        if (before == null || after == null) return null
        if (after.windows.keys.any { it !in before.windows }) return true
        val target = before.target
        if (target != null && target in before.windows) {
            val now = after.windows[target] ?: return true
            if (now != before.windows[target]) return true
        }
        if (before.content == null || after.content == null) return null
        return before.content != after.content
    }

    fun seen(before: Reading?, after: Reading?, events: Boolean): Seen = Seen(changed(before, after), events)

    /** Apps whose window events are never an app's reaction to an action: the status bar and the shade. */
    val SYSTEM_UI: Set<String> = setOf("com.android.systemui")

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

/**
 * Finding an element by what it says, for an id that is not one of the latest read's ("network-internet",
 * "Do Not Disturb"): small models often name the element instead of giving its id. Pure, so it is unit-tested.
 */
internal object ElementNames {
    class Label(val text: String?, val clickable: Boolean)

    private val ID = Regex("""^n?\d+$""")
    private val NON_WORD = Regex("""[^\p{L}\p{N}]+""")
    private val CAMEL = Regex("""(\p{Ll})(\p{Lu})""")

    /**
     * Lower case, camel case split, "&" as "and", punctuation and "and" dropped: "Network & internet",
     * "network-internet" and "networkAndInternet" agree.
     */
    fun norm(s: String): String = s.replace(CAMEL, "$1 $2").lowercase().replace("&", " and ").split(NON_WORD).filter { it.isNotEmpty() && it != "and" }.joinToString(" ")

    /**
     * The index of the label [name] means: the same words first, else a label containing them; clickable first, then
     * the shortest. Null for real ids ("n12") and names too short to mean anything.
     */
    /** True when [name] reads as an element's name rather than an id ("n12") or a stray token. */
    fun isName(name: String): Boolean {
        val q = norm(name)
        return q.length >= 3 && !ID.matches(q.replace(" ", ""))
    }

    fun match(name: String, labels: List<Label>): Int? {
        if (!isName(name)) return null
        val q = norm(name)
        val normed = labels.map { it.text?.let(::norm).orEmpty() }
        val order = compareBy<Int> { if (labels[it].clickable) 0 else 1 }.thenBy { normed[it].length }
        normed.indices.filter { normed[it] == q }.minWithOrNull(order)?.let { return it }
        return normed.indices.filter { normed[it].isNotEmpty() && (" ${normed[it]} ").contains(" $q ") }.minWithOrNull(order)
    }
}
