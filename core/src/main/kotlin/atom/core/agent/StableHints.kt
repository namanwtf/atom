package atom.core.agent

/**
 * The feature notes (memory, skills, Engram and the rest) a conversation's system prompt was last built with, kept for
 * its follow-ups when the only change since is lines added.
 *
 * The notes are built again for every run. A task that saves to memory adds a line to the memory note, so the next
 * message in the same conversation would get a different system prompt, and the model would read the whole prompt
 * again instead of reusing the part it already read: about 10,000 tokens, more than eight minutes on a slow test
 * phone. What the task added is in its own tool calls, so the earlier note still holds for that conversation.
 *
 * A note with a line removed or changed (memory edited or cleared, a skill switched off) is always taken fresh, so
 * "forget this" takes effect on the next message. So is every note of a new conversation, of one picked up more than
 * [keepMs] after its last run, and of one whose set of notes changed.
 */
class StableHints(
    private val keepMs: Long = KEEP_MS,
    private val maxConversations: Int = MAX_CONVERSATIONS,
    private val now: () -> Long = System::currentTimeMillis,
) {
    private class Kept(val hints: List<Pair<String, String>>, val at: Long)

    private val kept = object : LinkedHashMap<String, Kept>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Kept>): Boolean = size > maxConversations
    }

    /** The notes for this run of [conversationId], given the [fresh] ones (feature id to note), in the same order. */
    @Synchronized
    fun forRun(conversationId: String, fresh: List<Pair<String, String>>): List<Pair<String, String>> {
        val t = now()
        val earlier = kept[conversationId]?.takeIf { t - it.at in 0..keepMs }?.hints
        val hints = if (earlier == null) fresh else merge(earlier, fresh)
        kept[conversationId] = Kept(hints, t)
        return hints
    }

    @Synchronized
    fun forget(conversationId: String) {
        kept.remove(conversationId)
    }

    companion object {
        /** Long enough for follow-ups to find the prompt still cached; a chat picked up later reads the notes fresh. */
        const val KEEP_MS: Long = 30 * 60_000L
        const val MAX_CONVERSATIONS: Int = 16

        internal fun merge(earlier: List<Pair<String, String>>, fresh: List<Pair<String, String>>): List<Pair<String, String>> {
            if (earlier.map { it.first } != fresh.map { it.first }) return fresh
            return earlier.zip(fresh) { old, new -> if (onlyAdded(old.second, new.second)) old else new }
        }

        /** True when [fresh] is [earlier] with lines added (or the same): every earlier line is still there, in order. */
        internal fun onlyAdded(earlier: String, fresh: String): Boolean {
            if (earlier == fresh) return true
            val old = earlier.lines()
            var i = 0
            for (line in fresh.lines()) {
                if (i < old.size && line == old[i]) i++
            }
            return i == old.size
        }
    }
}
