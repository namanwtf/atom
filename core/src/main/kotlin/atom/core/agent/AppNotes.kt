package atom.core.agent

/**
 * Notes the app adds to the user's message for the model only: the clock time, steps that worked before, what ATOM
 * replayed, what was on screen. A small model sometimes copies them into its answer; they are taken out of the
 * answer the user sees. Pure, so it is unit-tested.
 */
object AppNotes {
    private val NOTE = Regex(
        """^\[(Current time:|Steps that worked for a similar request|ATOM repeated steps that worked|ATOM opened |ATOM tried to open |What was on screen when the user said)[^\n]*(\n[^\n]*)*]$""",
    )

    /** [answer] without whole paragraphs that are one of the app's own notes; unchanged when nothing else is left. */
    fun stripEchoes(answer: String): String {
        val parts = answer.split(Regex("\\n\\s*\\n"))
        val kept = parts.filterNot { NOTE.matches(it.trim()) }
        if (kept.size == parts.size || kept.all { it.isBlank() }) return answer
        return kept.joinToString("\n\n").trim()
    }
}
