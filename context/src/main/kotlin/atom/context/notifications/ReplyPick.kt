package atom.context.notifications

import java.util.Locale

/**
 * Which chat notification "reply to Sam" means, among the notifications showing that have a reply box. Pure, so it
 * is unit-tested; the reply tool reads the notifications and sends the reply.
 */
internal object ReplyPick {
    /** One notification with a reply action: its key, app, title (the sender or chat) and conversation title. */
    data class Candidate(val key: String, val app: String, val title: String, val conversation: String?, val postedAt: Long)

    sealed interface Pick {
        data class One(val candidate: Candidate) : Pick
        data class Many(val options: List<Candidate>) : Pick
        data object None : Pick
    }

    /**
     * The chat [from] names, optionally only in [app] (its label, any case): the title or conversation the same as
     * [from] first, else one whose words hold every word of [from] ("Sam" for "Sam Lee", "family" for "Family
     * group"). Several notifications of one chat are one (the newest). A blank [from] takes the newest chat when it
     * is the only one.
     */
    fun pick(from: String, app: String?, candidates: List<Candidate>): Pick {
        val inApp = if (app.isNullOrBlank()) candidates else candidates.filter { norm(it.app).contains(norm(app)) }
        if (inApp.isEmpty()) return Pick.None
        val q = norm(from)
        val best = if (q.isEmpty()) {
            inApp
        } else {
            val qWords = q.split(' ')
            fun names(c: Candidate) = listOfNotNull(c.title, c.conversation).map(::norm)
            val exact = inApp.filter { c -> names(c).any { it == q } }
            exact.ifEmpty { inApp.filter { c -> names(c).any { n -> n.split(' ').let { w -> qWords.all { it in w } } } } }
        }
        val chats = best.groupBy { norm(it.app) to norm(it.conversation ?: it.title) }.values.map { g -> g.maxBy { it.postedAt } }
        return when (chats.size) {
            0 -> Pick.None
            1 -> Pick.One(chats[0])
            else -> Pick.Many(chats.sortedByDescending { it.postedAt }.take(6))
        }
    }

    /** Lower case, emoji and punctuation dropped; "Sam (2 messages)" is "sam 2 messages". */
    private fun norm(s: String): String = s.lowercase(Locale.ROOT).replace(Regex("[^\\p{L}\\p{N}]+"), " ").trim()
}
