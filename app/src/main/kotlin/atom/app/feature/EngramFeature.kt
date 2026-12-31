package atom.app.feature

import android.content.Context
import atom.app.link.EngramClient
import atom.app.link.EngramContext
import atom.app.link.EngramTools
import atom.core.tool.Tool
import atom.ui.feature.AtomFeature

/**
 * Engram as the user's memory journal, when the real Engram is installed: its tools, a short line saying what it holds,
 * and the few profile lines Engram allows ATOM ([EngramContext]). Nothing else of the memory goes out with a request
 * until the model asks for it, a page at a time.
 */
object EngramFeature : AtomFeature {
    override val id: String = "engram"

    override fun tools(context: Context): List<Tool> =
        if (EngramClient.find(context) != null) EngramTools.create(context) else emptyList()

    override fun promptHint(context: Context): String? {
        if (EngramClient.find(context) == null) return null
        val base = "## Engram\nEngram is the user's memory journal: what they save and see (notes, screenshots, saved " +
            "posts, documents, messages, people) and what earlier tasks did, on this phone and their other devices. ATOM " +
            "is the agent that acts on it. When a request needs something the user saved, saw or did before, call " +
            "${EngramTools.SEARCH} with a few key words, then ${EngramTools.GET} for one item; ask only for what the " +
            "request needs. For what is coming up (this week's events, plans, what the user has on), call " +
            "${EngramTools.UPCOMING}. For what the user usually does (their routines), call ${EngramTools.ROUTINES}. To keep a note or text the user asks to save for later, use ${EngramTools.SAVE}; for a short " +
            "fact about the user, use ${EngramTools.REMEMBER}."
        val profile = EngramContext.profileHint(EngramContext.profile(context)) ?: return base
        return base + "\n\n" + profile
    }
}
