package atom.core.guide

import atom.core.tool.Risk
import atom.core.tool.Tool
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.serialization.json.JsonObject
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

/**
 * "Show me how": instead of tapping, ATOM rings the element to tap on the real screen, says one short step, and waits
 * until the user taps it themselves; then the next step. "Just do it" hands the work back to ATOM. This file is the
 * pure part: which words ask for which mode ([GuideIntent]), when a step counts as done ([GuideCheck]), what the model
 * is told after a step ([GuideCheck.resultText]) and, code-enforced, which tools a run in this mode may use
 * ([GuideGate]). The phone side (the highlight, the accessibility events) lives in the device and overlay modules.
 */
object GuideIntent {
    /** Asks to be shown, in chat as well as by voice: "show me how", "teach me", "walk me through", "guide me". */
    private val EXPLICIT = Regex(
        """\b(?:show me (?:how|where|the way|what to (?:tap|press|do))|teach me|walk me through|guide me|talk me through|""" +
            """point (?:me to|it out|out where)|show me on (?:my|the) (?:phone|screen))\b""",
    )

    /** "Where do I change my wallpaper", "where can I find Bluetooth": looking for a place on the phone. */
    private val WHERE_I = Regex("""\bwhere (?:do|can|should|would) i\b""")

    /** A how-to question: answered in words in a chat (with a "Show me" offer), shown on the screen in Live. */
    private val HOW_TO = Regex(
        """(?:^|[.!?]\s*)(?:(?:so|ok|okay|hey|um|and|but|please|atom)[, ]+)*(?:how (?:do|can|should|would|could) i|how to|where (?:do|can|should|would) i|""" +
            """where(?:'s| is| are) (?:the|my)\b|how do you (?:turn|change|set|find|get|open|switch|make))\b""",
    )

    /** A bare "show me" (with nothing after it to show): "can you show me?", "just show me", "show me instead". */
    private val BARE_SHOW = Regex("""\bshow me(?=\s*(?:$|[.!?,;]|please\b|instead\b|again\b|now\b|first\b|then\b))""")

    /** "Just do it", "do it for me", "you do it", "take over": ATOM acts again. */
    private val ACT = Regex(
        """\b(?:just do it|do it for me|you do it|do it yourself|you can do it|can you do it|could you do it|please do it|""" +
            """go ahead and do it|take over|do the rest|do it now|finish it for me|you (?:tap|press) it|tap it for me)\b|""" +
            """^(?:(?:ok|okay|fine|then|please|just|no|nah)[, ]+)*do it(?: please)?[.!]*$""",
    )

    /** What a user says to move on inside a guide: "ok", "next", "done", "I did it", "what now", "I can't find it". */
    private val FOLLOW_UP = Regex(
        """^(?:(?:ok|okay|yes|yeah|yep|sure|right|alright|and|so|um|then|now)[, ]*)*""" +
            """(?:next|next step|done|i did it|did it|i tapped it|tapped|got it|what now|now what|and now|then what|what next|""" +
            """what'?s next|where now|i can'?t find it|i don'?t see it|where is it|which one|this one|here|found it|go on|continue|keep going|""" +
            """ok|okay|yes|yeah|sure|right|alright|and then)?[.!?]*$""",
    )

    private fun clean(text: String): String =
        text.lowercase().replace('’', '\'').replace(Regex("""\s+"""), " ").trim()

    /** True when [text] asks to be shown how, not to have it done. [spoken]: said in Live or voice, where a how-to question counts. */
    fun wantsGuide(text: String, spoken: Boolean = false): Boolean {
        val t = clean(text)
        if (t.isEmpty() || ACT.containsMatchIn(t)) return false
        return EXPLICIT.containsMatchIn(t) || WHERE_I.containsMatchIn(t) || BARE_SHOW.containsMatchIn(t) || (spoken && HOW_TO.containsMatchIn(t))
    }

    /** True when [text] hands the work back to ATOM ("just do it"). */
    fun wantsAct(text: String): Boolean = ACT.containsMatchIn(clean(text))

    /** A how-to question ("how do I turn on dark mode?"): a chat answer to it offers "Show me". */
    fun isHowTo(text: String): Boolean {
        val t = clean(text)
        return t.isNotEmpty() && !wantsAct(t) && (HOW_TO.containsMatchIn(t) || EXPLICIT.containsMatchIn(t))
    }

    /** A short reply that only moves an ongoing guide on ("ok", "next", "I did it"). */
    fun isFollowUp(text: String): Boolean {
        val t = clean(text)
        return t.isEmpty() || (t.split(' ').size <= MAX_FOLLOW_UP_WORDS && FOLLOW_UP.matches(t))
    }

    /**
     * Whether the turn that starts with [text] runs in guide mode. "Just do it" always acts; a request to be shown
     * always guides; a bare follow-up keeps the mode of the guide before it ([guiding]); anything else is an ordinary
     * request, done by ATOM.
     */
    fun guideFor(text: String, spoken: Boolean, guiding: Boolean): Boolean = when {
        wantsAct(text) -> false
        wantsGuide(text, spoken) -> true
        guiding && isFollowUp(text) -> true
        else -> false
    }

    /**
     * The mode after the user's latest words in a live session: [words] holds everything heard, one utterance per line
     * (the newest last). Only the newest utterance decides; with none yet, [guiding] stays.
     */
    fun modeAfter(words: String, guiding: Boolean): Boolean {
        val last = words.split('\n').lastOrNull { it.isNotBlank() } ?: return guiding
        return guideFor(last, spoken = true, guiding = guiding)
    }

    /** What the chat's "Show me" chip sends: a request to be shown the answer's steps on the phone. */
    const val SHOW_ME_REQUEST = "Show me how on my screen."

    private const val MAX_FOLLOW_UP_WORDS = 6

    /** Added to a guide run's instructions. */
    val PROMPT = """
        Show-me mode is on: the user wants to learn how to do this on their own phone, not to have it done. Do not tap,
        type, scroll or change settings yourself; those tools refuse in this mode. Instead:
        1. First open the app the steps are in with open_app (Settings for a phone setting; ATOM's own chat is not
           it), then call read_screen.
        2. Call guide_step with the id of the ONE element the user should tap next and a short step to say ("Tap
           Display"). It rings that element on the real screen and waits until the user taps it.
        3. Its result shows the new screen with fresh ids: call guide_step again for the next element, one at a time.
        4. After the last step, say in one short sentence that they did it.
        If the element is not on screen (it is further down), call guide_step without an id and say "Scroll down a
        little". If the user says "just do it", do the steps yourself with the normal tools.
    """.trimIndent()
}

/** A rectangle in screen pixels. */
data class GuideBox(val left: Int, val top: Int, val right: Int, val bottom: Int) {
    val width: Int get() = right - left
    val height: Int get() = bottom - top
    val centerX: Int get() = (left + right) / 2
    val centerY: Int get() = (top + bottom) / 2
    val area: Long get() = width.toLong().coerceAtLeast(0) * height.toLong().coerceAtLeast(0)
    val isEmpty: Boolean get() = width <= 0 || height <= 0

    fun contains(x: Int, y: Int): Boolean = x in left until right && y in top until bottom

    fun grown(by: Int): GuideBox = GuideBox(left - by, top - by, right + by, bottom + by)
}

/** Something the user did on the screen while a step waits, read from the phone's accessibility events. */
sealed interface GuideEvent {
    /** The user tapped an element ([box] and [text] when the app tells them). */
    data class Click(val box: GuideBox?, val text: String?, val pkg: String?) : GuideEvent

    /** Another window or page came up: an app, a dialog, a new settings page. [title] is what the event names. */
    data class Window(val pkg: String?, val title: String?) : GuideEvent

    /** The user scrolled a list. */
    data class Scrolled(val pkg: String?) : GuideEvent
}

/** How a step ended. */
enum class GuideEnd {
    /** The user tapped the ringed element. */
    Tapped,

    /** The screen moved on (a new page or app) without a tap event the app reported. */
    Moved,

    /** The user spoke or typed first: the step stops at once and the model hears what they said. */
    Interrupted,

    /** Nothing happened in time. */
    TimedOut,
}

/** When a step counts as done, and what the model is told. Pure, so it is unit-tested. */
object GuideCheck {
    /** How far outside the ring a tap still counts, in pixels (a finger is wider than a thin label). */
    const val SLACK_PX = 24

    /**
     * What the step waits for: the ringed element's [box] and [label] (none for a step with no element, "scroll down a
     * little"), the app it is in, and the window [title] it started on, when known.
     */
    data class Target(val box: GuideBox?, val label: String?, val pkg: String?, val title: String? = null)

    /**
     * Whether [event] finishes the step for [target]: a tap on the ringed element (its place, or its text when the app
     * gives no place), or another app or page coming up; a step with no element is done by any tap, scroll or new page.
     * A tap elsewhere does not count: the ring stays until the right element is tapped or the screen moves on.
     * [screen] is the whole screen, so a "tap" an app reports for a whole page is not taken as a tap on the element.
     */
    fun done(target: Target, event: GuideEvent, screen: GuideBox? = null): GuideEnd? = when (event) {
        is GuideEvent.Click -> if (tappedTarget(target, event, screen)) GuideEnd.Tapped else null
        is GuideEvent.Window -> if (moved(target, event)) GuideEnd.Moved else null
        is GuideEvent.Scrolled -> if (target.box == null) GuideEnd.Moved else null
    }

    private fun tappedTarget(target: Target, click: GuideEvent.Click, screen: GuideBox?): Boolean {
        val box = target.box ?: return true
        if (click.pkg != null && target.pkg != null && click.pkg != target.pkg) return false
        val hit = click.box?.takeUnless { it.isEmpty }
        if (hit != null) {
            // The app reports the tapped view: the ringed element itself, or the row around it (a settings entry
            // reports its whole row, the ring may be on its title), but not a page-sized container.
            if (box.grown(SLACK_PX).contains(hit.centerX, hit.centerY)) return true
            val pageSized = screen != null && !screen.isEmpty && hit.area * 2 > screen.area
            return !pageSized && hit.contains(box.centerX, box.centerY) && hit.area <= box.area * MAX_ROW_FACTOR
        }
        val label = target.label?.trim()?.lowercase().orEmpty()
        val text = click.text?.trim()?.lowercase().orEmpty()
        return label.isNotEmpty() && text.isNotEmpty() && (text == label || text.startsWith(label) || label.startsWith(text))
    }

    private fun moved(target: Target, window: GuideEvent.Window): Boolean {
        if (window.pkg != null && target.pkg != null && window.pkg != target.pkg) return true
        val title = window.title?.trim()?.takeIf { it.isNotEmpty() } ?: return false
        val before = target.title?.trim()?.takeIf { it.isNotEmpty() }
        // A page whose title is the ringed element's label is where that tap leads ("Display" opens "Display").
        if (target.label != null && title.equals(target.label.trim(), ignoreCase = true)) return true
        return before != null && !title.equals(before, ignoreCase = true)
    }

    /** A row may be this many times the size of the ringed element inside it and still count as a tap on it. */
    private const val MAX_ROW_FACTOR = 25L

    /**
     * What the model is told when step [step] ended with [end]: after a tap or a new page, the screen as it is now
     * ([screen], read by the tool) and to go on; after an interruption, to listen; after the time ran out, to ask.
     */
    fun resultText(end: GuideEnd, step: Int, label: String?, screen: String?, waitedS: Int, said: String? = null): String {
        val what = label?.takeIf { it.isNotBlank() }?.let { "\"${it.take(60)}\"" } ?: "it"
        val now = screen?.takeIf { it.isNotBlank() }?.let { "\nThe screen now (fresh ids):\n$it" }.orEmpty()
        return when (end) {
            GuideEnd.Tapped ->
                "Step $step done: the user tapped $what themselves.$now\nGive the next step the same way with guide_step, " +
                    "or, if that was the last one, tell the user in one short sentence that they did it."
            GuideEnd.Moved ->
                "Step $step done: the screen moved on (the user went ahead).$now\nGive the next step with guide_step, or, " +
                    "if they are where they wanted to be, tell them in one short sentence."
            GuideEnd.Interrupted ->
                "Step $step stopped before the user tapped: they " + (if (said.isNullOrBlank()) "said something" else "said: \"${said.take(200)}\"") +
                    ". The ring is gone. Answer what they said, or plan again from the screen; if they asked you to do it " +
                    "(\"just do it\"), do the steps yourself now."
            GuideEnd.TimedOut ->
                "Step $step: the user did not tap $what within $waitedS s. The ring is gone. Ask briefly whether they " +
                    "found it, or point at it again."
        }
    }
}

/** A run in show-me mode: while [on], only looking and pointing tools run ([GuideGate]). Mutable: "just do it" turns it off. */
class GuideRun(on: Boolean) : AbstractCoroutineContextElement(Key) {
    @Volatile
    var on: Boolean = on

    companion object Key : CoroutineContext.Key<GuideRun>
}

/**
 * Code-enforced show-me mode: in a run whose [GuideRun] is on, every tool that would change the phone refuses, so a
 * model that forgets the mode cannot tap, type or change a setting for the user. Looking (reading the screen, the web,
 * notes), opening the app to start from, and pointing ([TOOL]) still run. Checked first by the tool gate, before any
 * approval is asked.
 */
object GuideGate {
    const val TOOL = "guide_step"

    /** Run in show-me mode besides every read-only tool: opening the app to start from, and pointing. */
    private val ALLOWED = setOf(TOOL, "open_app", "list_apps", "wait", "enable_tools", "end_live", "release_phone_control")

    const val REFUSAL = "Not done: show-me mode is on, so the user taps, not ATOM. Point at the element with guide_step " +
        "(its id from read_screen and one short step to say) and wait for the user. Only if the user says \"just do it\" " +
        "may you do it yourself."

    /** The refusal for calling [tool] ([name]) with [args] in show-me mode, or null when it may run. */
    fun refusal(name: String, tool: Tool, args: JsonObject): String? {
        if (name in ALLOWED) return null
        val risk = runCatching { tool.riskFor(args) }.getOrDefault(Risk.Sensitive)
        return if (risk == Risk.Read) null else REFUSAL
    }

    /** [refusal] for the run this is called in: null outside show-me mode. */
    suspend fun check(name: String, tool: Tool, args: JsonObject): String? {
        val run = currentCoroutineContext()[GuideRun] ?: return null
        return if (run.on) refusal(name, tool, args) else null
    }
}
