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

    /**
     * What the check found. [changed] null: the screen could not be read before or after. [diff]: what differed, for
     * the words of the outcome.
     */
    data class Seen(val changed: Boolean?, val events: Boolean, val diff: Diff? = null) {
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

    /** One visible node: [shape] is what places it (class, view id, state, bounds, children), [says] its text. */
    data class Node(val shape: Long, val says: String, val box: Box)

    /**
     * One look at the apps on screen, for comparing before and after an action. [windows]: each app window by id
     * (not the status bar, the notification shade or ATOM's own), with what identifies it (type, title), never its
     * focus, layer or bounds, which change on their own while the shade closes or an app comes to the front.
     * [target]: the window whose content is compared, the one the tapped element is in (else the app in front), and
     * [nodes] its visible nodes in order; null when it could not be read. [onSystem]: the target is a system window
     * (the open shade), so the system's own events count for it.
     */
    data class Reading(val windows: Map<Int, Long>, val target: Int?, val nodes: List<Node>?, val onSystem: Boolean = false)

    /**
     * What differed. [changed] as in [Seen]; [why] in a few words when it did. [other]: something changed only away from
     * the aimed-at element (an app refreshing a summary, a card loading, a clock), which proves nothing about the
     * action; [elsewhere] names such texts.
     */
    data class Diff(val changed: Boolean?, val why: String? = null, val other: Boolean = false, val elsewhere: List<String> = emptyList())

    /**
     * Whether the apps visibly changed between [before] and [after] (read from the same [Reading.target]): a window
     * opened (a dialog, a menu, the keyboard, another app), the target window closed or changed, or what is at [aim],
     * the element the action was aimed at, changed (a new page in its place, its state, its text, its position). A
     * window that went away on its own (a starting window, a toast) is not the action's doing, and neither is a change
     * only elsewhere in the window (Settings refreshes its summaries and loads cards when it comes to the front, on a
     * slow phone well after it reported settled). With no [aim] (a scroll, a swipe) any change in the window counts.
     * Null when the content could not be read on one side and no window says otherwise: never taken for a change.
     */
    fun diff(before: Reading?, after: Reading?, aim: Box? = null): Diff {
        if (before == null || after == null) return Diff(null)
        if (after.windows.keys.any { it !in before.windows }) return Diff(true, "a new window opened")
        val target = before.target
        if (target != null && target in before.windows) {
            val now = after.windows[target] ?: return Diff(true, "the window closed")
            if (now != before.windows[target]) return Diff(true, "the window changed")
        }
        val a = before.nodes ?: return Diff(null)
        val b = after.nodes ?: return Diff(null)
        if (a == b) return Diff(false)
        if (aim == null) return Diff(true, "the screen changed")
        if (a.filter { at(it, aim) } != b.filter { at(it, aim) }) return Diff(true, "the tapped element changed")
        val texts = if (a.size == b.size) a.indices.filter { a[it].says != b[it].says }.map { b[it].says.replace(SEP, ' ').trim() } else emptyList()
        return Diff(false, other = true, elsewhere = texts.filter { it.isNotEmpty() }.distinct().take(2))
    }

    fun changed(before: Reading?, after: Reading?, aim: Box? = null): Boolean? = diff(before, after, aim).changed

    /**
     * Nothing that would count as the action's effect changed between two looks taken before it ([diff] is not true):
     * the screen is steady enough to tell the action's effect from the app's own updates.
     */
    fun steady(first: Reading?, second: Reading?, aim: Box? = null): Boolean = diff(first, second, aim).changed != true

    /**
     * [events] are window events from apps. A change only away from the aimed-at element counts as an event: something
     * happened, so nothing is tried again, and it is not reported done either.
     */
    fun seen(before: Reading?, after: Reading?, events: Boolean, aim: Box? = null): Seen {
        val d = diff(before, after, aim)
        return Seen(d.changed, events || d.other, d)
    }

    /** Separates a node's text from its description in [Node.says]. */
    const val SEP = '\u0001'

    /**
     * A node at [aim]: it overlaps the aimed-at element and is not one of its containers (a container also changes
     * when anything else in it does).
     */
    private fun at(n: Node, aim: Box): Boolean =
        n.box.intersects(aim) && !(n.box != aim && n.box.left <= aim.left && n.box.top <= aim.top && n.box.right >= aim.right && n.box.bottom >= aim.bottom)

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
