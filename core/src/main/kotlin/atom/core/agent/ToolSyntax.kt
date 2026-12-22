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

    /**
     * The tools in [toolNames] that [answer] writes out as a command or as a call in JSON
     * (`{"name": "set_timer", "arguments": …}`) instead of calling them. A small model sometimes ends with the call as
     * text and says it is done, so nothing ran.
     */
    fun written(answer: String, toolNames: Collection<String>): Set<String> {
        val names = toolNames.filter { it.contains('_') && answer.contains(it) }
        if (names.isEmpty()) return emptySet()
        val command = command(names)
        val json = Regex("\"name\"\\s*:\\s*\"(" + names.sortedByDescending { it.length }.joinToString("|") { Regex.escape(it) } + ")\"")
        val found = json.findAll(answer).map { it.groupValues[1] }.toMutableSet()
        command.findAll(answer).forEach { m -> names.filter { Regex("\\b" + Regex.escape(it) + "\\b").containsMatchIn(m.value) }.maxByOrNull { it.length }?.let(found::add) }
        return found
    }

    /** Sends the model back when its answer wrote [tools] out instead of calling them. */
    fun writtenNote(tools: Collection<String>): String {
        val list = tools.sorted().joinToString(", ")
        return "Your reply wrote $list as text, so it did not run and the request is not done yet. Call $list now as a " +
            "real tool call. Then tell the user in plain words what was done, without tool names."
    }

    /**
     * The tool in [toolNames] when the whole of [answer] is one call written in JSON (`{"name": "global_action",
     * "arguments": …}`, fenced or not), null otherwise. Any tool counts, screen ones too: the user would see nothing
     * but the JSON. A small model answered "Now reply with just the word QUEUED." that way.
     */
    fun onlyCall(answer: String, toolNames: Collection<String>): String? {
        val body = answer.trim().removePrefix("```json").removePrefix("```").removeSuffix("```").trim()
        if (!body.startsWith("{") || !body.endsWith("}")) return null
        val name = ONLY_NAME.find(body)?.groupValues?.get(1) ?: return null
        return name.takeIf { it in toolNames }
    }

    /** Sends the model back when its whole answer was a call written as JSON ([onlyCall]). */
    fun onlyCallNote(tool: String): String =
        "Your reply was a call to $tool written as text, so nothing ran and the user would see only that text. If the " +
            "request needs a tool, make a real tool call. If it does not, answer the user in plain words."

    private val ONLY_NAME = Regex("\"name\"\\s*:\\s*\"([A-Za-z0-9_]+)\"")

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
