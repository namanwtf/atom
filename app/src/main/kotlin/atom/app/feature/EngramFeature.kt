package atom.app.feature

import android.content.Context
import atom.app.link.EngramClient
import atom.app.link.EngramTools
import atom.core.tool.Tool
import atom.ui.feature.AtomFeature

/**
 * Engram as the user's memory, when the real Engram is installed: its tools and one short line saying what it holds.
 * Nothing of the memory goes out with a request until the model asks for it, a page at a time.
 */
object EngramFeature : AtomFeature {
    override val id: String = "engram"

    override fun tools(context: Context): List<Tool> =
        if (EngramClient.find(context) != null) EngramTools.create(context) else emptyList()

    override fun promptHint(context: Context): String? {
        if (EngramClient.find(context) == null) return null
        return "## Engram\nThe user keeps what they save and see in the Engram app: notes, screenshots, saved posts, " +
            "documents, messages and people. When a request needs something the user saved or saw before, call " +
            "${EngramTools.SEARCH} with a few key words, then ${EngramTools.GET} for one item; ask only for what the " +
            "request needs. To keep a note or text the user asks to save for later (not a short fact about them), use ${EngramTools.SAVE}."
    }
}
