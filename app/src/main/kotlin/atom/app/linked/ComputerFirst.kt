package atom.app.linked

import atom.core.tool.Tool
import atom.core.tool.ToolArgumentException
import atom.core.tool.ToolContext
import atom.core.tool.ToolResult
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * While a linked computer is connected, the phone's own file tools say so when a file is not there: a model asked
 * about a file "on my computer" can reach for them first, and the plain "No such file" left it answering that the
 * file did not exist. The note names the tools that do reach the computer. A file_read that misses on the phone reads
 * the same path on the computer itself, when the computer offers computer_file_read: a small model told to switch
 * tools often answered that the file did not exist instead (run 52878939182, lm). Reading is all it does; the
 * computer still decides what it lets the phone read. Without a connected computer (no computer_ tool in the list)
 * nothing changes.
 */
object ComputerFirst {
    private val PHONE_FILE_TOOLS = setOf("file_read", "file_list", "file_info", "file_find", "file_grep", "view_image")

    fun note(computerTools: List<String>): String =
        " This looked on the phone. If the user meant their linked computer, use " +
            computerTools.filter { it == "computer_files_list" || it == "computer_file_read" }.ifEmpty { computerTools }.joinToString(" or ") +
            " (paths like \"Documents/name.txt\")."

    fun wrap(tools: List<Tool>): List<Tool> {
        val computer = tools.map { it.spec.name }.filter { it.startsWith("computer_") }
        if (computer.isEmpty()) return tools
        val note = note(computer)
        val computerRead = tools.firstOrNull { it.spec.name == "computer_file_read" }
        return tools.map {
            if (it.spec.name in PHONE_FILE_TOOLS) Noted(it, note, computerRead.takeIf { _ -> it.spec.name == "file_read" }) else it
        }
    }

    /** Said before what the computer gave, so the model and the person know where the file was. */
    const val FROM_COMPUTER = "Not on this phone; this is the file on the linked computer (computer_file_read):\n"

    private class Noted(private val inner: Tool, private val note: String, private val computerRead: Tool?) : Tool by inner {
        override suspend fun run(args: JsonObject, ctx: ToolContext): ToolResult {
            val r = try {
                inner.run(args, ctx)
            } catch (e: ToolArgumentException) {
                if (!missing(e.message)) throw e
                fromComputer(args, ctx)?.let { return it }
                throw ToolArgumentException(e.message + note)
            }
            if (!r.isError || !missing(r.text)) return r
            return fromComputer(args, ctx) ?: r.copy(text = r.text + note)
        }

        /** The same path read on the computer, or null when there is no such tool or it has no such file either. */
        private suspend fun fromComputer(args: JsonObject, ctx: ToolContext): ToolResult? {
            val read = computerRead ?: return null
            val path = (args["path"] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() } ?: return null
            val r = runCatching { read.run(JsonObject(mapOf("path" to JsonPrimitive(path))), ctx) }.getOrNull() ?: return null
            if (r.isError) return null
            return r.copy(text = FROM_COMPUTER + r.text)
        }

        private fun missing(text: String?) =
            text != null && (text.contains("No such file") || text.contains("does not exist") || text.contains("not found", ignoreCase = true))
    }
}
