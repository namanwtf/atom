package atom.core.agent

/**
 * The app a request starts by opening: "Open the Settings app and tap Network & internet" -> "Settings". ATOM opens it
 * itself before the model's first call ([Replay.opening]), which saves a model turn and keeps a small model from
 * tapping the wrong icon on the home screen. Only the name is read here; the caller opens it only when it is exactly
 * an installed app's name, so "start a timer" or "open my last email" never open anything. Pure, so it is unit-tested.
 */
object OpenFirst {
    private val OPEN = Regex(
        """^(?:please\s+)?(?:(?:can|could|would) you\s+)?(?:please\s+)?(?:open|launch)\s+(?:up\s+)?(?:the\s+|my\s+)?""" +
            """(.+?)(?:\s+app)?(?=\s*(?:$|[,.;!?]|\s(?:and|then)\b))""",
        RegexOption.IGNORE_CASE,
    )

    /** The app name the request starts by opening, or null. */
    fun appName(request: String): String? {
        val name = OPEN.find(request.trim())?.groupValues?.get(1)?.trim()?.trim('"', '\'') ?: return null
        return name.takeIf { it.isNotEmpty() && it.length <= MAX_NAME && it.split(' ').size <= MAX_WORDS }
    }

    /** What [request] asks after opening the app ("tap Network & internet"); empty when opening it is all. */
    fun rest(request: String): String {
        val m = OPEN.find(request.trim()) ?: return ""
        return request.trim().substring(m.range.last + 1).trim()
            .replace(LEAD, "").trim().trimEnd('.', '!', '?').trim()
    }

    private val LEAD = Regex("""^(?:[,.;!?]\s*)*(?:and\s+then|and|then)?\s*""", RegexOption.IGNORE_CASE)

    /** The label in [labels] that is exactly [name], ignoring case and spaces; null when none or several are. */
    fun match(name: String, labels: Collection<String>): String? {
        val key = name.filterNot { it.isWhitespace() }.lowercase()
        val hits = labels.filter { it.filterNot(Char::isWhitespace).lowercase() == key }.distinct()
        return hits.singleOrNull()
    }

    private const val MAX_NAME = 40
    private const val MAX_WORDS = 4
}
