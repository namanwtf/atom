package atom.app.linked

import atom.core.llm.ToolSpec
import atom.core.tool.Risk
import atom.core.tool.Tool
import atom.core.tool.ToolArgumentException
import atom.core.tool.ToolContext
import atom.core.tool.ToolResult
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertSame
import kotlin.test.assertTrue

class ComputerFirstTest {
    private class T(name: String, val answer: (JsonObject) -> ToolResult = { ToolResult.ok("ok") }) : Tool {
        override val spec = ToolSpec(name, name, JsonObject(emptyMap()))
        override val risk = Risk.Read
        val asked = ArrayList<JsonObject>()
        override suspend fun run(args: JsonObject, ctx: ToolContext): ToolResult {
            asked += args
            return answer(args)
        }
    }

    private fun path(p: String) = JsonObject(mapOf("path" to JsonPrimitive(p)))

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
    fun aFileReadThatMissesOnThePhoneReadsTheSamePathOnTheComputer() = runBlocking {
        val pc = T("computer_file_read") { a -> if ((a["path"] as JsonPrimitive).content == "Documents/a.txt") ToolResult.ok("word: kettle") else ToolResult.error("no such file") }
        val tools = ComputerFirst.wrap(listOf(T("file_read") { throw ToolArgumentException("No such file: /data/x/Documents/a.txt") }, pc))
        val r = tools[0].run(path("Documents/a.txt"), ctx)
        assertTrue(!r.isError && r.text == ComputerFirst.FROM_COMPUTER + "word: kettle", r.text)
        assertEquals(listOf(path("Documents/a.txt")), pc.asked)

        // Not on the computer either: the phone's answer, with the note.
        val e = assertFailsWith<ToolArgumentException> { tools[0].run(path("Documents/b.txt"), ctx) }
        assertTrue(e.message!!.startsWith("No such file") && "This looked on the phone." in e.message!!, e.message)
    }

    @Test
    fun onlyFileReadFallsBackAndOnlyWhenTheComputerCanRead() = runBlocking {
        val pc = T("computer_file_read") { ToolResult.ok("word") }
        val tools = ComputerFirst.wrap(listOf(T("file_list") { ToolResult.error("Documents does not exist (scope app).") }, pc))
        assertTrue(tools[0].run(path("Documents"), ctx).text.contains("This looked on the phone."))
        assertTrue(pc.asked.isEmpty(), "file_list does not read on the computer")
        val noRead = ComputerFirst.wrap(listOf(T("file_read") { ToolResult.error("No such file: a.txt") }, T("computer_files_list")))
        assertTrue(noRead[0].run(path("a.txt"), ctx).text.contains("use computer_files_list"))
    }

    @Test
    fun aFileThatIsThereAndOtherToolsAreLeftAlone() = runBlocking {
        val tools = ComputerFirst.wrap(listOf(T("file_read") { ToolResult.ok("hello") }, T("tap") { ToolResult.error("No such file") }, T("computer_file_read")))
        assertEquals("hello", tools[0].run(JsonObject(emptyMap()), ctx).text)
        assertEquals("No such file", tools[1].run(JsonObject(emptyMap()), ctx).text)
    }
}
