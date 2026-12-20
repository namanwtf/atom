package atom.device.messaging

/**
 * The addresses compose_email writes to, from what the model passed ("sam@x.com, priya@y.org", "Sam <sam@x.com>").
 * A part that is not an address (a person's name) is kept apart, so the tool can ask for a contacts_search first.
 * Pure, so it is unit-tested.
 */
internal object EmailAddresses {
    data class Parsed(val addresses: List<String>, val notAddresses: List<String>)

    private val ADDRESS = Regex("[^@\\s<>(),;:\"]+@[^@\\s<>(),;:\"]+\\.[^@\\s<>(),;:\"]+")
    private val ANGLED = Regex("<([^<>]*)>")
    private val SEPARATORS = Regex("[,;\\n]+")
    private val SPACES = Regex("\\s+")

    /** True when [s] is one plain email address. */
    fun isAddress(s: String): Boolean = ADDRESS.matches(s.trim())

    /** Splits [raw] on commas, semicolons and new lines; "Name <address>" keeps the address. */
    fun parse(raw: String?): Parsed {
        val addresses = mutableListOf<String>()
        val others = mutableListOf<String>()
        for (piece in raw.orEmpty().split(SEPARATORS)) {
            val part = piece.trim().removePrefix("mailto:").trim()
            if (part.isEmpty()) continue
            val inner = ANGLED.find(part)?.groupValues?.get(1)?.trim()
            val words = part.split(SPACES)
            when {
                inner != null && isAddress(inner) -> addresses += inner
                isAddress(part) -> addresses += part
                // "a@x.com b@y.com": addresses separated by spaces only.
                words.size > 1 && words.all(::isAddress) -> addresses += words
                else -> others += part
            }
        }
        return Parsed(addresses.distinctBy { it.lowercase() }, others)
    }
}
