package atom.device.screen

/**
 * A delete that names a different item than the user did. In the real-app benchmark (run 52805389340, task b18) the
 * user asked to delete the note called Old ideas; the model opened Notes, which showed another note, and tapped
 * Delete on "Are you sure you want to delete note 'General note'?". The approval named only the button, and the
 * wrong note was gone.
 *
 * Before a Delete tap asks the user, the item the confirmation names in quotes is compared with the user's words. When
 * the words do not name it (and do not point at an item without naming one: "this", "all", "the last"), the tap is
 * turned back to the model once with [note]: cancel and open the item the user named. The same tap again, on the same
 * named item, goes on to the usual approval, so a request worded differently from the item's name never gets stuck.
 * Pure, so it is unit-tested.
 */
internal object WrongItem {
    /** The quoted name after delete, remove, erase or trash: "delete note 'General note'?", "Delete “beach.png”?". */
    private val NAMED = Regex(
        """\b(?:delete|remove|erase|trash|discard)\b[^'"‘“«\n]{0,40}['"‘“«]([^'"’”»\n]{1,80})['"’”»]""",
        RegexOption.IGNORE_CASE,
    )

    /** Words that point at an item without naming it: the user meant whatever is open, or every one. */
    private val POINTS = Regex(
        """\b(?:this|these|that|those|it|them|all|every|everything|each|current|open|last|latest|newest|oldest|first|recent)\b""",
        RegexOption.IGNORE_CASE,
    )

    @Volatile
    private var warned: String? = null

    /** The item a delete confirmation on screen names, from the latest read's [texts]; null when none is named. */
    fun named(texts: Collection<String>): String? =
        texts.firstNotNullOfOrNull { t ->
            // Not an attribute of the screen read (desc="…"): a name has a letter or digit and no '='.
            NAMED.find(t)?.groupValues?.get(1)?.trim()?.takeIf { n -> n.any(Char::isLetterOrDigit) && '=' !in n }
        }

    /**
     * The note for the model instead of asking the user, or null to ask as usual: [texts] are the latest screen read's
     * labels, [words] the user's request (null outside a task, where nothing is turned back).
     */
    fun refusal(texts: Collection<String>, words: String?): String? {
        if (words.isNullOrBlank()) return null
        val name = named(texts) ?: return null
        if (mentions(words, name) || POINTS.containsMatchIn(words)) return null
        val key = key(name)
        if (warned == key) return null
        warned = key
        return note(name)
    }

    fun note(name: String): String =
        "Not tapped: this deletes \"$name\", which the user's request does not name. If it is the wrong item, tap " +
            "Cancel, open the one the user named and delete that. If it is the right one, tap Delete again."

    /** A new task: an earlier warning does not carry over. */
    fun reset() {
        warned = null
    }

    /** Whether [words] name [name]: the whole name, or its file name without the extension (beach for beach.png). */
    internal fun mentions(words: String, name: String): Boolean {
        val w = " " + key(words) + " "
        val n = key(name)
        val stem = key(name.substringBeforeLast('.', name))
        return (n.isNotEmpty() && w.contains(" $n ")) || (stem.length >= 3 && w.contains(" $stem "))
    }

    private fun key(s: String): String =
        s.lowercase().replace(Regex("""[^\p{L}\p{N}]+"""), " ").trim()
}
