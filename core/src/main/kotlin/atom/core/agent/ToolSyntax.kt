package atom.core.agent

/**
 * A small model sometimes ends with ATOM's own commands for the user to type ("To pause it, use
 * `scheduled_task_manage id=4f2… action=pause`"). Those are for the model, not for people: a sentence or list line
 * that holds one is dropped, and one plain line says the user can just ask. Only a known tool name written as a
 * command counts: in backticks, with key=value arguments, or followed by "(". A plain answer is unchanged. Pure, so
 * it is unit-tested.
 */
object ToolSyntax {
    const val ASK_LINE = "To change or stop it, just ask me."

    /** [answer] without the parts that show [toolNames] as commands; unchanged when there are none. */
    fun plain(answer: String, toolNames: Collection<String>): String {
        val names = toolNames.filter { it.contains('_') }
        if (names.isEmpty() || names.none { answer.contains(it) }) return answer
        val command = command(names)
        if (!command.containsMatchIn(answer)) return answer
        val lines = answer.lines().mapNotNull { line ->
            if (!command.containsMatchIn(line)) return@mapNotNull line
            val kept = sentences(line).filterNot { command.containsMatchIn(it) }.joinToString(" ").trim()
            // A list line or line that was only the command goes; its bullet or label alone is not worth keeping.
            kept.takeUnless { it.isBlank() || LABEL_ONLY.matches(it) }
        }
        val text = lines.joinToString("\n").replace(Regex("\\n{3,}"), "\n\n").trim()
        if (text.isBlank()) return answer
        return if (ASKS.containsMatchIn(text)) text else "$text\n\n$ASK_LINE"
    }

    private fun command(names: List<String>): Regex {
        val alt = names.sortedByDescending { it.length }.joinToString("|") { Regex.escape(it) }
        // `name …`, name key=value …, or name( …
        return Regex("""`\s*(?:$alt)\b[^`]*`|\b(?:$alt)(?:\s+[A-Za-z_]+\s*=\s*\S+)+|\b(?:$alt)\s*\(""")
    }

    /** Sentences of one line, each with its end mark; a dot inside a command ("id=4f2.a") is not an end. */
    private fun sentences(line: String): List<String> = line.split(Regex("""(?<=[.!?])\s+(?=[A-Z\-*•(])""")).filter { it.isNotBlank() }

    private val LABEL_ONLY = Regex("""^\s*(?:[-*•]|\d+[.)])?\s*(?:[^.!?]{0,40}:)?\s*$""")
    private val ASKS = Regex("""\b(just )?ask me\b""", RegexOption.IGNORE_CASE)
}
