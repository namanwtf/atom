package atom.extend.memory

/**
 * MEMORY.md as single entries, one per bullet or line, for a linked memory app (Engram) that keeps facts one by one.
 * Headings name the section an entry came from; the starting template, code blocks and comments are not entries.
 */
object MemoryItems {
    data class Entry(val text: String, val section: String?, val preference: Boolean)

    /** Longest entry; a longer line is cut at a word with "…". */
    const val MAX_CHARS = 300

    private val HEADING = Regex("^#{1,6}\\s+(.+?)\\s*#*\\s*$")
    private val MARKER = Regex("^(?:[-*+]|\\d{1,3}[.)])\\s+(?:\\[[ xX]]\\s+)?")
    private val PREF_SECTION = Regex("(?i)\\b(prefer|preference|likes?|dislikes?|settings?|style|tone)")
    private val PREF_TEXT = Regex("(?i)^(prefers?|likes?|dislikes?|wants?|always|never|hates?|loves?)\\b")

    fun split(text: String): List<Entry> {
        if (MemoryText.isEmpty(text)) return emptyList()
        val template = MemoryText.TEMPLATE.lines().map { it.trim() }.filter { it.startsWith("- ") }.toSet()
        val out = LinkedHashMap<String, Entry>()
        var section: String? = null
        var fenced = false
        var comment = false
        for (raw in text.lines()) {
            val line = raw.trim()
            if (line.startsWith("```")) {
                fenced = !fenced
                continue
            }
            if (fenced) continue
            if (comment) {
                if (line.contains("-->")) comment = false
                continue
            }
            if (line.startsWith("<!--")) {
                if (!line.contains("-->")) comment = true
                continue
            }
            HEADING.matchEntire(line)?.let {
                section = it.groupValues[1].trim()
                continue
            }
            if (line.isEmpty() || line in template || line.all { it == '-' || it == '*' || it == '_' || it == '|' || it == ' ' }) continue
            val body = line.replace(MARKER, "").replace(Regex("\\s+"), " ").trim()
            if (body.length < 2) continue
            val pref = section?.let { PREF_SECTION.containsMatchIn(it) } == true || PREF_TEXT.containsMatchIn(body)
            val cut = cut(body)
            out.putIfAbsent(cut.lowercase(), Entry(cut, section, pref))
        }
        return out.values.toList()
    }

    fun cut(text: String, max: Int = MAX_CHARS): String {
        if (text.length <= max) return text
        val head = text.take(max - 1)
        val at = head.lastIndexOf(' ')
        return (if (at > max / 2) head.take(at) else head).trimEnd() + "…"
    }
}
