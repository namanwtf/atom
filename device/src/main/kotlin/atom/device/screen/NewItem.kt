package atom.device.screen

/**
 * Typing into an item that is already there when the user asked for a new one. In the real-app benchmark (run
 * 52809336683, task wb) the user asked to save a price "in a new note called Kettle"; the model opened Notes, which
 * showed its existing General note, and typed "Kettle" and the price into it instead of tapping "Create a new note".
 *
 * Before text is typed, the name the request gives the new item is looked for on the latest screen read. When the
 * screen does not show it, offers a way to make something new (New, Create, Add or +), and the text is more than the
 * name itself (typing the name into a new item's title box is how it is made), the typing is turned back to the model
 * once with [note]. The same typing again goes ahead, so a screen that names the item differently never gets stuck.
 * Pure, so it is unit-tested.
 */
internal object NewItem {
    /** "a new note called Kettle", "new list named 'Trip'", "a new file titled notes.txt". */
    private val ASKED = Regex(
        """\bnew\s+([\p{L}]{2,20})\s+(?:called|named|titled)\s+['"‘“«]?([^'"’”»,;!?\n]{1,60}?)['"’”»]?(?=\s*(?:$|[.,;!?](?:\s|$)|\n|\s(?:and|with|in|on|at|to|for|from|by|about|that|which|then|today|tomorrow|saying)\b))""",
        RegexOption.IGNORE_CASE,
    )

    /** A way on screen to make something new: "Create a new note", "New list", "Add", a "+" button. */
    private val MAKES = Regex("""\b(?:new|create|add)\b|^\s*["']?\+["']?\s*$""", RegexOption.IGNORE_CASE)

    @Volatile
    private var warned: String? = null

    /** The kind and name of the new item the user asked for, or null when the request asks for none by name. */
    fun asked(words: String): Pair<String, String>? =
        ASKED.find(words)?.let { m -> m.groupValues[1].lowercase() to m.groupValues[2].trim() }
            ?.takeIf { (_, name) -> name.any(Char::isLetterOrDigit) }

    /**
     * The note for the model instead of typing, or null to type: [texts] are the latest screen read's labels, [words]
     * the user's request (null outside a task, where nothing is turned back), [typed] the text about to be typed.
     */
    fun refusal(texts: Collection<String>, words: String?, typed: String): String? {
        if (words.isNullOrBlank() || typed.isBlank()) return null
        val (kind, name) = asked(words) ?: return null
        val n = key(name)
        val t = key(typed)
        // Typing the name, or its start, into a new item's title box is how the new item is made.
        if (n.isEmpty() || t == n || (t.isNotEmpty() && (n + " ").startsWith("$t "))) return null
        if (texts.any { (" " + key(it) + " ").contains(" $n ") }) return null
        if (texts.none { MAKES.containsMatchIn(it) }) return null
        if (warned == n) return null
        warned = n
        return note(kind, name)
    }

    fun note(kind: String, name: String): String =
        "Not typed: the user asked for a new $kind called \"$name\", and this screen does not show \"$name\", so it is " +
            "probably an existing $kind. Make the new $kind first (its New, Create, Add or + button), name it " +
            "\"$name\", then type into it. If this already is the new $kind, type again."

    /** A new task: an earlier warning does not carry over. */
    fun reset() {
        warned = null
    }

    private fun key(s: String): String =
        s.lowercase().replace(Regex("""[^\p{L}\p{N}]+"""), " ").trim()
}
