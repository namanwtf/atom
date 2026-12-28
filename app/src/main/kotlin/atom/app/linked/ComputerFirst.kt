package atom.app.linked

import atom.core.tool.Tool
import atom.core.tool.ToolArgumentException
import atom.core.tool.ToolContext
import atom.core.tool.ToolResult
import kotlinx.serialization.json.JsonObject

/**
 * While a linked computer is connected, the phone's own file tools say so when a file is not there: a model asked
 * about a file "on my computer" can reach for them first, and the plain "No such file" left it answering that the
 * file did not exist. The note names the tools that do reach the computer. Without a connected computer (no
 * computer_ tool in the list) nothing changes.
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
        return tools.map { if (it.spec.name in PHONE_FILE_TOOLS) Noted(it, note) else it }
    }

    private class Noted(private val inner: Tool, private val note: String) : Tool by inner {
        override suspend fun run(args: JsonObject, ctx: ToolContext): ToolResult {
            val r = try {
                inner.run(args, ctx)
            } catch (e: ToolArgumentException) {
                if (missing(e.message)) throw ToolArgumentException(e.message + note) else throw e
            }
            return if (r.isError && missing(r.text)) r.copy(text = r.text + note) else r
        }

        private fun missing(text: String?) =
            text != null && (text.contains("No such file") || text.contains("does not exist") || text.contains("not found", ignoreCase = true))
    }
}
