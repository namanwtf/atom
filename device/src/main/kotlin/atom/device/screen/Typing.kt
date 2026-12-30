package atom.device.screen

/**
 * What type_text says when it replaced text a field already held. In the real-app benchmark (run 52805389340, task
 * b16) the model was asked to add "oranges" to a note holding "apples, milk", typed without append, and the result
 * said only "Typed 7 chars": the note's text was gone and nothing told the model. Now the result names what was
 * replaced, so the model can put it back. Pure, so it is unit-tested.
 */
internal object Typing {
    private const val MAX_SHOWN = 200

    /** The note added to the result, or "" when nothing was lost: [before] was empty, kept, or [append] was used. */
    fun replacedNote(before: String, typed: String, append: Boolean): String {
        if (append) return ""
        val old = before.trim()
        if (old.isEmpty() || typed.contains(old)) return ""
        val shown = if (old.length > MAX_SHOWN) old.take(MAX_SHOWN) + "…" else old
        return "; it replaced the text the field had: \"$shown\". If that should have stayed, type it again with the " +
            "new text, or use append=true"
    }
}
