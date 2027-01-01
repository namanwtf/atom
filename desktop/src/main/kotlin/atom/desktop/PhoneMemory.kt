package atom.desktop

/**
 * What the phone remembers about the user, as the computer reads it over the link (docs/V5.md, step 6: one memory,
 * kept on the phone). [parse] turns the phone's `memory_read` answer into single items, one per line or bullet, the
 * way the phone splits its memory for Engram; each keeps its exact [Item.line] so it can be forgotten.
 */
object PhoneMemory {
    /** The phone's tools for reading and forgetting. */
    const val READ = "memory_read"
    const val FORGET = "memory_forget"

    /**
     * One thing remembered. [line] is the exact line in the phone's memory (for forgetting), null for what Engram keeps,
     * which is changed in Engram itself.
     */
    data class Item(val text: String, val section: String?, val line: String?)

    /**
     * One answer of `memory_read`: its items, where the next page starts (null when this was the last) and the section
     * its last line is in, where the next page carries on.
     */
    data class Page(val items: List<Item>, val nextOffset: Int?, val section: String? = null)

    /** The lines the phone's memory starts with, which say nothing about the user yet. */
    private val TEMPLATE = setOf(
        "- Name: unknown. Ask the user what to call them once, naturally, then record it here.",
        "- Long-term preferences: none recorded yet (language, tone, units, recurring needs). Record them as the user shares them.",
    )

    private val LINES = Regex("^--- lines (\\d+)-(\\d+) ---$")
    private val MORE = Regex("^--- more: offset=(\\d+) ---$")
    private val HEADING = Regex("^#{1,6}\\s+(.+?)\\s*#*\\s*$")
    private val MARKER = Regex("^(?:[-*+]|\\d{1,3}[.)])\\s+(?:\\[[ xX]]\\s+)?")
    private val ENGRAM = Regex("^What (?:the user keeps in Engram|Engram kept about the user)\\b")

    fun parse(answer: String, section: String? = null): Page {
        val all = answer.lines()
        val at = all.indexOfFirst { LINES.matches(it.trim()) }
        if (at < 0) return Page(emptyList(), null)
        val (from, to) = LINES.matchEntire(all[at].trim())!!.destructured
        val count = (to.toInt() - from.toInt() + 1).coerceAtLeast(0)
        val body = all.drop(at + 1).take(count)
        val rest = all.drop(at + 1 + count)
        val next = rest.firstNotNullOfOrNull { MORE.matchEntire(it.trim())?.groupValues?.get(1)?.toIntOrNull() }
        val (found, endSection) = items(body, section)
        val items = found.toMutableList()
        // What Engram keeps comes after the phone's own file; shown, but forgotten in Engram.
        val engram = rest.indexOfFirst { ENGRAM.containsMatchIn(it.trim()) }
        if (engram >= 0) {
            rest.drop(engram + 1).takeWhile { it.trim().startsWith("- ") }.forEach { l ->
                val text = l.trim().removePrefix("- ").trim()
                if (text.length >= 2 && items.none { it.text.equals(text, ignoreCase = true) }) items += Item(text, "Engram", null)
            }
        }
        return Page(items, next, endSection)
    }

    /** The items in [body], lines of the phone's memory file; [start] is the section the page starts in. */
    private fun items(body: List<String>, start: String?): Pair<List<Item>, String?> {
        val out = LinkedHashMap<String, Item>()
        var section = start
        var fenced = false
        var comment = false
        for (raw in body) {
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
            if (line.isEmpty() || line in TEMPLATE || line.all { it == '-' || it == '*' || it == '_' || it == '|' || it == ' ' }) continue
            val text = line.replace(MARKER, "").replace(Regex("\\s+"), " ").trim()
            if (text.length < 2) continue
            out.putIfAbsent(text.lowercase(), Item(text, section, raw.trimEnd('\r')))
        }
        return out.values.toList() to section
    }

    /** The items whose words or section contain [query] (all of them for a blank one). */
    fun search(items: List<Item>, query: String): List<Item> {
        val q = query.trim()
        if (q.isEmpty()) return items
        val words = q.lowercase().split(Regex("\\s+"))
        return items.filter { i ->
            val hay = (i.text + " " + i.section.orEmpty()).lowercase()
            words.all { it in hay }
        }
    }
}
