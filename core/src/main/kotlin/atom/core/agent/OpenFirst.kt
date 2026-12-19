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

    /**
     * The taps [rest] starts with, by the name of what to tap, and what is left after them: "tap Network & internet"
     * -> (["Network & internet"], ""); "tap Wi-Fi and then type home" -> (["Wi-Fi"], "type home"). A part splits off
     * at "then", or at "and" or a comma only where the next part starts with an action word, so "tap Sound and
     * vibration" stays one name. At most [MAX_TAPS].
     */
    fun taps(rest: String): Pair<List<String>, String> {
        val parts = rest.trim().split(SPLIT).map { it.trim().trimEnd('.', '!', '?', ',').trim() }
        val names = ArrayList<String>()
        for (part in parts) {
            if (names.size >= MAX_TAPS) break
            val name = TAP.matchEntire(part)?.groupValues?.get(1)?.trim()?.trim('"', '\'', '“', '”')?.trim() ?: break
            if (name.isEmpty() || name.length > MAX_NAME || name.split(' ').size > MAX_TAP_WORDS || UNSURE.containsMatchIn(name)) break
            names += name
        }
        return names to parts.drop(names.size).joinToString(" and then ").trim()
    }

    private const val VERBS = "tap|press|click|select|choose|hit|type|enter|write|send|search|scroll|swipe|turn|switch|toggle|open|go|set|call|find|check|read|play"
    private val SPLIT = Regex("""\s*,?\s+(?:and\s+then|then)\s+|\s*,?\s+and\s+(?=(?:$VERBS)\b)|\s*,\s*(?=(?:$VERBS)\b)""", RegexOption.IGNORE_CASE)
    private val TAP = Regex("""^(?:tap|press|click|select|choose|hit)\s+(?:on\s+)?(?:the\s+)?(.+?)(?:\s+(?:button|option|tab|item))?$""", RegexOption.IGNORE_CASE)

    /** Words that make it more than a name to tap ("the first result", "it", "something about ..."). */
    private val UNSURE = Regex("""^(?:it|that|this|them|one|first|second|third|last|any|some|each|every|all)\b|\b(?:result|results|which|where|whichever|until|if)\b""", RegexOption.IGNORE_CASE)

    private val LEAD = Regex("""^(?:[,.;!?]\s*)*(?:and\s+then|and|then)?\s*""", RegexOption.IGNORE_CASE)

    /** The label in [labels] that is exactly [name], ignoring case and spaces; null when none or several are. */
    fun match(name: String, labels: Collection<String>): String? {
        val key = name.filterNot { it.isWhitespace() }.lowercase()
        val hits = labels.filter { it.filterNot(Char::isWhitespace).lowercase() == key }.distinct()
        return hits.singleOrNull()
    }

    private const val MAX_NAME = 40
    private const val MAX_WORDS = 4
    private const val MAX_TAPS = 3
    private const val MAX_TAP_WORDS = 5
}
