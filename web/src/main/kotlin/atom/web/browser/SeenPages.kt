package atom.web.browser

/**
 * The whole-page texts a browser session already gave the model, so reading the same page again (another
 * browser_extract mode, or after browser_open already showed all of it) answers with a short note instead of the same
 * text: a small model on a slow phone otherwise keeps re-reading a page that lacks what was asked and never answers.
 * Whitespace is ignored when comparing, since the article and text modes space the same words differently.
 */
internal class SeenPages {
    private val seen = HashSet<String>()

    /** Records [text] as read at [url]; true when the same text was already read there. */
    fun mark(url: String?, text: String): Boolean {
        val words = text.split(WHITESPACE).filter { it.isNotEmpty() }.joinToString(" ")
        if (words.isEmpty()) return false
        if (seen.size >= MAX) seen.clear()
        return !seen.add("${url.orEmpty()}\u0000${words.length}\u0000${words.hashCode()}")
    }

    fun clear() = seen.clear()

    companion object {
        const val MAX = 64
        private val WHITESPACE = Regex("\\s+")
        const val NOTE = "This is the same text ATOM already read on this page earlier in this task; there is nothing more " +
            "on it. Answer the user from it now, or say plainly that the page does not have what they asked for."
    }
}
