package atom.app.linked

import atom.core.llm.ToolSpec
import atom.core.tool.Risk
import atom.core.tool.Tool
import atom.core.tool.ToolArgumentException
import atom.core.tool.ToolContext
import atom.core.tool.ToolResult
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertSame
import kotlin.test.assertTrue

class ComputerFirstTest {
    private class T(name: String, val answer: () -> ToolResult = { ToolResult.ok("ok") }) : Tool {
        override val spec = ToolSpec(name, name, JsonObject(emptyMap()))
        override val risk = Risk.Read
        override suspend fun run(args: JsonObject, ctx: ToolContext) = answer()
    }

    private val ctx = object : ToolContext {
        override val taskId = "t"
        override suspend fun confirm(action: String) = true
    }

    @Test
    fun withoutAComputerTheToolsAreUnchanged() {
        val tools = listOf(T("file_read"), T("tap"))
        assertSame(tools, ComputerFirst.wrap(tools))
    }

    @Test
    fun aMissingFileOnThePhoneNamesTheComputersTools() = runBlocking {
        val tools = ComputerFirst.wrap(listOf(
            T("file_read") { throw ToolArgumentException("No such file: /data/x/Documents/a.txt") },
            T("file_list") { ToolResult.error("Documents does not exist (scope app).") },
            T("computer_files_list"), T("computer_file_read"), T("computer_run"),
        ))
        val e = assertFailsWith<ToolArgumentException> { tools.first { it.spec.name == "file_read" }.run(JsonObject(emptyMap()), ctx) }
        assertTrue(e.message!!.startsWith("No such file: /data/x/Documents/a.txt This looked on the phone."), e.message)
        assertTrue("computer_files_list or computer_file_read" in e.message!!, e.message)
        val listed = tools.first { it.spec.name == "file_list" }.run(JsonObject(emptyMap()), ctx)
        assertTrue(listed.isError && "use computer_files_list or computer_file_read" in listed.text, listed.text)
    }

    @Test
    fun aFileThatIsThereAndOtherToolsAreLeftAlone() = runBlocking {
        val tools = ComputerFirst.wrap(listOf(T("file_read") { ToolResult.ok("hello") }, T("tap") { ToolResult.error("No such file") }, T("computer_file_read")))
        assertEquals("hello", tools[0].run(JsonObject(emptyMap()), ctx).text)
        assertEquals("No such file", tools[1].run(JsonObject(emptyMap()), ctx).text)
    }
}
