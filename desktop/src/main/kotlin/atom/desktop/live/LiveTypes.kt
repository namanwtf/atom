package atom.desktop.live

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull

/**
 * ATOM Live on the computer: the user talks or types while ATOM watches the screen and works the computer
 * ([LiveMode.Do]), or shows where to click instead ([LiveMode.Guide]). These are the plain types the session,
 * the overlay and the tests share.
 */
enum class LiveMode { Do, Guide }

/** What Live is doing right now, as the pill shows it. */
enum class LivePhase {
    /** Waiting for the user: listening when the microphone is on, else waiting for typing. */
    Ready,

    /** The user is speaking (the microphone hears words). */
    Hearing,

    /** The model is deciding the next step. */
    Thinking,

    /** ATOM is clicking, typing or pressing keys. */
    Acting,

    /** A highlight is on screen; ATOM waits for the user to click it. */
    Guiding,

    /** A question is on screen (pay, delete, send, post): nothing happens until the user answers. */
    Asking,

    /** ATOM is speaking. */
    Speaking,
}

/** How the user can talk in this session. */
sealed interface VoiceKind {
    /** A real-time voice model of the provider the user chose (OpenAI Realtime, Gemini Live). */
    data class Realtime(val provider: String) : VoiceKind

    /** Speech to text with the user's own key ([service]), then the chosen model, then the computer's own voice. */
    data class Dictation(val service: String) : VoiceKind

    /** No way to turn speech into words with the user's keys: typing only, with the reason in plain words. */
    data class TypeOnly(val why: String) : VoiceKind
}

/** A yes-or-no question before a step that pays, deletes, sends or posts. Only a click on the pill answers it. */
data class LiveQuestion(val action: String, val reason: String)

/**
 * A highlight in guide mode: the control at [x], [y] (its top-left corner) of size [w] × [h], in screen points, and
 * the one line shown next to it.
 */
data class GuideMark(val x: Int, val y: Int, val w: Int, val h: Int, val caption: String, val step: Int) {
    val centerX: Int get() = x + w / 2
    val centerY: Int get() = y + h / 2

    /** Whether a click at [px], [py] is on the control, with [slack] points to spare around it. */
    fun contains(px: Int, py: Int, slack: Int = 0): Boolean =
        px >= x - slack && px <= x + w + slack && py >= y - slack && py <= y + h + slack
}

/** Something that keeps Live from seeing, hearing or using the computer, with the fix in plain words. */
data class LiveProblem(val what: String, val fix: String, val pane: SettingsPane?)

/** The system settings page that fixes a [LiveProblem]. */
enum class SettingsPane { ScreenRecording, Accessibility, Microphone, WindowsMicrophone }

/** Everything the pill and the other overlays show. */
data class LiveUi(
    val on: Boolean = false,
    val mode: LiveMode = LiveMode.Do,
    val phase: LivePhase = LivePhase.Ready,
    /** The user's last words, spoken or typed. */
    val heard: String = "",
    /** What ATOM is doing now, e.g. "Opening Safari…"; null between steps. */
    val doing: String? = null,
    /** ATOM's last words to the user. */
    val said: String = "",
    val muted: Boolean = false,
    /** Whether the microphone is open right now. */
    val listening: Boolean = false,
    val voice: VoiceKind = VoiceKind.TypeOnly(""),
    val question: LiveQuestion? = null,
    val guide: GuideMark? = null,
    /** ATOM is using the mouse and keyboard: the screen border shows. */
    val controlling: Boolean = false,
    /** When the session ends on its own (ms since the epoch); 0 when off. */
    val endsAt: Long = 0,
    val problems: List<LiveProblem> = emptyList(),
    /** Why the last session ended, shown until the next one. */
    val ended: String? = null,
    /** The shortcut that starts and ends Live, as the user presses it ("⌘⇧Space", "Ctrl+Alt+Space"). */
    val shortcut: String = "",
)

/** What the user's words ask of Live itself, before they go to the model. */
enum class LiveIntent { Request, Stop, JustDoIt, End }

/** Reading the user's words for the few commands Live handles itself. Pure. */
object LiveWords {
    private val SPACES = Regex("\\s+")
    private val PUNCT = Regex("[.,!?;:…\"'“”]")

    private val APOSTROPHE = Regex("['’]")

    /** Lower case, apostrophes dropped ("that's" is "thats"), other marks made spaces. */
    private fun clean(text: String) = text.lowercase().replace(APOSTROPHE, "").replace(PUNCT, " ").replace(SPACES, " ").trim()

    private val STOP = setOf(
        "stop", "stop it", "stop that", "stop now", "cancel", "cancel that", "wait", "wait wait", "hold on", "pause",
        "never mind", "nevermind", "no stop", "atom stop", "hey atom stop", "stop please", "please stop",
    )
    private val DO_IT = setOf(
        "just do it", "do it", "do it for me", "you do it", "do it yourself", "go ahead and do it", "please do it",
        "just do it for me", "can you do it", "can you just do it", "ok do it", "okay do it", "ok just do it", "okay just do it",
    )
    private val END = setOf(
        "bye", "goodbye", "good bye", "bye atom", "end live", "stop live", "close live", "exit live", "that's all",
        "thats all", "that is all", "we're done", "were done", "i'm done", "im done", "end the session",
    )

    fun intent(text: String): LiveIntent {
        val t = clean(text)
        return when {
            t.isEmpty() -> LiveIntent.Stop
            t in STOP -> LiveIntent.Stop
            t in DO_IT -> LiveIntent.JustDoIt
            t in END -> LiveIntent.End
            else -> LiveIntent.Request
        }
    }

    private val GUIDE_START = listOf("show me how", "show me where", "show me", "how do i", "how can i", "how to", "where do i", "where is", "guide me", "teach me", "walk me through", "help me find")

    /** The mode a new request asks for: "show me how to…", "how do I…" guide; anything else is done for the user. */
    fun modeFor(text: String): LiveMode {
        val t = clean(text).removePrefix("on my computer ").removePrefix("please ").removePrefix("can you ")
        return if (GUIDE_START.any { t.startsWith(it) }) LiveMode.Guide else LiveMode.Do
    }
}

/** The caption for a step, as the pill shows it while ATOM works: short, in plain words, ending in "…". Pure. */
object Captions {
    fun forCall(name: String, args: JsonObject, mac: Boolean = false): String {
        fun s(k: String) = (args[k] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
        fun b(k: String) = (args[k] as? JsonPrimitive)?.booleanOrNull == true
        val target = quoteOf(s("target"))
        return when (name) {
            "computer_click" -> when {
                b("right") -> "Right-clicking ${target ?: "there"}…"
                b("double") -> "Opening ${target ?: "it"}…"
                else -> "Clicking ${target ?: "there"}…"
            }
            "computer_type" -> typing(s("text"), s("target"))
            "computer_key" -> "Pressing ${keysShown(s("keys"), mac)}…"
            "computer_scroll" -> if (((args["amount"] as? JsonPrimitive)?.intOrNull ?: 5) < 0) "Scrolling up…" else "Scrolling down…"
            "computer_open_app" -> "Opening ${s("name").ifBlank { "the app" }}…"
            "computer_open" -> "Opening ${siteOf(s("target"))}…"
            "computer_wait" -> "Waiting for it to load…"
            "computer_point" -> "Showing you where to click…"
            else -> "Working…"
        }
    }

    /** "Typing the address…" for a web address, "Typing “hello”…" for a few words, else "Typing…". */
    internal fun typing(text: String, target: String): String {
        val t = text.trim()
        val into = target.lowercase()
        return when {
            ADDRESS.matches(t) || "address" in into || "url" in into -> "Typing the address…"
            "search" in into -> "Typing the search…"
            "password" in into -> "Typing the password…"
            t.isNotEmpty() && t.length <= 24 && '\n' !in t -> "Typing “$t”…"
            else -> "Typing…"
        }
    }

    private val ADDRESS = Regex("(?i)^(https?://)?[\\w-]+(\\.[\\w-]+)+(/\\S*)?$")

    /** The label in curly quotes, cut to a readable length; null when there is none. */
    internal fun quoteOf(label: String): String? {
        val l = label.replace(SPACES, " ").trim().trim('"', '“', '”')
        if (l.isEmpty()) return null
        return "“" + (if (l.length > 32) l.take(31).trimEnd() + "…" else l) + "”"
    }

    private val SPACES = Regex("\\s+")

    /** "ctrl+shift+t" as people write it: "Ctrl+Shift+T", or "⌘⇧T" on a Mac. */
    fun keysShown(spec: String, mac: Boolean): String {
        val parts = spec.lowercase().split('+').map { it.trim() }.filter { it.isNotEmpty() }
        if (parts.isEmpty()) return "a key"
        if (mac) {
            val symbols = mapOf("cmd" to "⌘", "command" to "⌘", "meta" to "⌘", "shift" to "⇧", "alt" to "⌥", "option" to "⌥", "opt" to "⌥", "ctrl" to "⌃", "control" to "⌃")
            val mods = parts.dropLast(1)
            if (mods.isNotEmpty() && mods.all { it in symbols }) return mods.joinToString("") { symbols.getValue(it) } + name(parts.last())
        }
        return parts.joinToString("+") { name(it) }
    }

    private fun name(key: String): String = when (key) {
        "enter", "return" -> "Enter"
        "esc", "escape" -> "Esc"
        "ctrl", "control" -> "Ctrl"
        "cmd", "command", "meta" -> "Cmd"
        "alt", "option", "opt" -> "Alt"
        "pgup", "pageup" -> "Page Up"
        "pgdn", "pagedown" -> "Page Down"
        "backspace" -> "Backspace"
        "del", "delete" -> "Delete"
        else -> if (key.length == 1) key.uppercase() else key.replaceFirstChar { it.uppercase() }
    }

    /** "https://www.example.com/a/b" -> "example.com"; a file name stays as it is. */
    internal fun siteOf(target: String): String {
        val t = target.trim()
        if (!t.contains("://")) return t.substringAfterLast('/').ifBlank { "it" }
        return t.substringAfter("://").substringBefore('/').removePrefix("www.").ifBlank { "the page" }
    }

    /** The pill's line while nothing else is said: what ATOM waits for. */
    fun waiting(ui: LiveUi): String = when {
        ui.question != null -> "Is this OK?"
        ui.guide != null -> "Your turn: ${ui.guide.caption}"
        ui.phase == LivePhase.Thinking -> if (ui.mode == LiveMode.Guide) "Finding the next step…" else "Thinking…"
        ui.muted -> "Muted. Type, or unmute to talk"
        ui.listening -> "Listening…"
        ui.voice is VoiceKind.TypeOnly -> "Type what you want ATOM to do"
        else -> "Talk or type"
    }
}
