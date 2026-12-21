package atom.core.agent

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject

/**
 * Text typed into a form that was never saved: a small model typed a note's name into an app's "Add a new note"
 * dialog, did not tap its OK, and said the note was made. When a run wants to finish and its last phone action was
 * typing, the screen is looked at once: if the typed text is still in a text field and a button that saves it (OK,
 * Save, Done, Add, Create...) is on screen, the model is sent back once to tap it. Pure, so it is unit-tested.
 */
object UnsavedForm {
    /** The tools that type into a field. */
    val TYPING: Set<String> = setOf("type_text", "paste_text")

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    /** The text a typing call put in, from its arguments; null when there is none. */
    fun typed(argumentsJson: String): String? = runCatching {
        (json.parseToJsonElement(argumentsJson).jsonObject["text"] as? JsonPrimitive)?.takeIf { it.isString }?.content
    }.getOrNull()?.trim()?.takeIf { it.isNotEmpty() }

    /** A button that saves or confirms what a form holds; one extra word is allowed ("Save note", "Add item"). */
    private val CONFIRM = Regex("""^(?:ok|okay|save|done|add|create|confirm|apply|submit|update)(?:\s+\p{L}+)?$""", RegexOption.IGNORE_CASE)

    /** A quoted label on a screen line: its text or its desc, never its hint. */
    private val LABEL = Regex("""(?:^|\s)(?:desc=)?"([^"]*)"""")

    private fun labels(line: String): List<String> =
        LABEL.findAll(line.substringBefore(" hint=\"").substringBefore(" (")).map { it.groupValues[1].trim() }.toList()

    /**
     * The label of a button on [screen] that would save [typed], when [typed] is still in an editable field there;
     * null otherwise. [screen] is a screen outline: one element per line, "edit" for a text field and "click" for
     * something that can be tapped.
     */
    fun button(screen: String, typed: String): String? {
        val key = typed.lineSequence().firstOrNull { it.isNotBlank() }?.trim()?.take(KEY_CHARS) ?: return null
        val lines = screen.lines()
        val held = lines.any { line -> " edit" in line && labels(line).any { it.contains(key, ignoreCase = true) } }
        if (!held) return null
        return lines.asSequence()
            .filter { " click" in it && " edit" !in it && " disabled" !in it }
            .flatMap { labels(it).asSequence() }
            .firstOrNull { CONFIRM.matches(it) }
    }

    fun note(typed: String, button: String): String {
        val shown = typed.lineSequence().first().trim().let { if (it.length > KEY_CHARS) it.take(KEY_CHARS) + "…" else it }
        return "You typed \"$shown\", but that form is still open with its \"$button\" button not tapped, so nothing is " +
            "saved yet. Tap \"$button\" now (read_screen gives its id), then do whatever the request still needs before " +
            "you answer. If the request asked only to type it and not save it, answer now instead."
    }

    private const val KEY_CHARS = 40
}
