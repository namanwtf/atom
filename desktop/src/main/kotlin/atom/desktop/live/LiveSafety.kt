package atom.desktop.live

import atom.core.agent.NamedPeople
import atom.core.tool.SensitiveTaps

/** What Live may do with one step, decided in code before the step runs, whatever the model was told or read. */
sealed interface Verdict {
    data object Go : Verdict

    /** Ask the user first, on the pill; the step runs only after a click on Allow. */
    data class Ask(val action: String, val reason: String) : Verdict

    /** Not done at all; [why] goes back to the model so it can tell the user. */
    data class Refuse(val why: String) : Verdict
}

/**
 * Live's safety rules for the computer, the same as the phone's: a click that pays, deletes or posts publicly asks
 * first ([SensitiveTaps], the phone's own list); a Send to someone the user did not name asks first; keys that delete
 * or close apps ask first; a password or card number is typed only when the user said it in this session; and ATOM
 * never clicks its own bar. The label of what is clicked comes from the model ([target]) and, where the system can tell,
 * from the screen itself ([seen], the accessibility label at that point); either one can make a step ask. Text on the
 * screen never counts as the user's words. Pure, so each rule is unit-tested.
 */
object LiveSafety {
    /** Buttons that send what was written to someone. */
    private val SEND = setOf(
        "send", "send now", "send message", "send email", "send mail", "send reply", "reply", "reply all", "reply to all",
        "forward", "send it", "submit", "share", "send invite", "send invitation", "invite",
    )

    /** A click at a place whose label is [target] (from the model) or [seen] (from the system), sending to [to]. */
    fun click(target: String?, seen: String?, to: String?, userWords: String): Verdict {
        val labels = listOfNotNull(target?.trim()?.takeIf { it.isNotEmpty() }, seen?.trim()?.takeIf { it.isNotEmpty() })
        if (labels.isEmpty()) return Verdict.Refuse("Say in target the words on what you click, then click again.")
        labels.firstNotNullOfOrNull { l -> SensitiveTaps.kind(l)?.let { l to it } }?.let { (label, kind) ->
            return Verdict.Ask("Click “${label.take(60)}”", kind.what)
        }
        val send = labels.firstOrNull { SensitiveTaps.normalize(it) in SEND } ?: return Verdict.Go
        val who = to?.trim().orEmpty()
        return when {
            who.isEmpty() -> Verdict.Ask("Click “${send.take(60)}”", "This would send something, and ATOM cannot tell who it goes to.")
            !NamedPeople.named(who, userWords) -> Verdict.Ask("Send to $who", "This would send something to $who, and you did not name them.")
            else -> Verdict.Go
        }
    }

    /** Keys pressed together, e.g. "cmd+backspace". */
    fun key(keys: String, userWords: String): Verdict {
        val parts = keys.lowercase().split('+').map { it.trim() }.filter { it.isNotEmpty() }.toSet()
        val mods = parts.intersect(MODIFIERS)
        val words = userWords.lowercase()
        if (mods.isNotEmpty() && parts.any { it in DELETE_KEYS }) {
            return Verdict.Ask("Press ${Captions.keysShown(keys, mac = false)}", "This key deletes or erases something.")
        }
        val closes = ("alt" in parts && "f4" in parts) || (parts.any { it in COMMAND } && "q" in parts)
        if (closes && CLOSE_WORDS.none { it in words }) {
            return Verdict.Ask("Press ${Captions.keysShown(keys, mac = false)}", "This closes the app; work that is not saved could be lost.")
        }
        return Verdict.Go
    }

    private val MODIFIERS = setOf("ctrl", "control", "cmd", "command", "meta", "shift", "alt", "option", "opt", "win", "super")
    private val DELETE_KEYS = setOf("backspace", "delete", "del")
    private val COMMAND = setOf("cmd", "command", "meta")
    private val CLOSE_WORDS = listOf("close", "quit", "exit", "shut")

    private val CARD = Regex("""\b(?:\d[ -]?){13,19}\b""")

    /** Typing [text]; [secureField] when the system says the field in focus hides what is typed (a password). */
    fun type(text: String, secureField: Boolean, userWords: String): Verdict {
        val said = userWords.contains(text.trim())
        if (secureField && text.isNotEmpty() && !said) {
            return Verdict.Refuse("This is a password field. ATOM types a password only when the user says it; ask the user to type it.")
        }
        if (CARD.containsMatchIn(text) && !said) {
            return Verdict.Refuse("That looks like a card number the user did not give. Ask the user to type it.")
        }
        return Verdict.Go
    }

    /** A click on ATOM's own bar or frame ([own], screen rectangles x, y, w, h) is never made. */
    fun onOwnWindow(x: Int, y: Int, own: List<IntArray>): Verdict =
        if (own.any { r -> x >= r[0] && x < r[0] + r[2] && y >= r[1] && y < r[1] + r[3] }) {
            Verdict.Refuse("That place is ATOM's own bar, not part of the user's screen. Click somewhere else.")
        } else Verdict.Go
}
