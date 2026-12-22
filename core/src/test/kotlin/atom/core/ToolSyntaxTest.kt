package atom.core

import atom.core.agent.ToolSyntax
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** ATOM's own commands never reach the user as something to type; plain answers are untouched. */
class ToolSyntaxTest {
    private val names = listOf("scheduled_task_create", "scheduled_task_manage", "scheduled_task_delete", "automation_list")

    @Test
    fun `a sentence with a command in backticks is dropped and the user is told to just ask`() {
        val answer = "I created \"Morning Water Reminder\". It runs daily at 09:00. " +
            "To pause it, use `scheduled_task_manage id=8c1f2 action=pause`."
        val out = ToolSyntax.plain(answer, names)
        assertFalse(out.contains("scheduled_task_manage"))
        assertFalse(out.contains("id="))
        assertTrue(out.startsWith("I created \"Morning Water Reminder\". It runs daily at 09:00."))
        assertTrue(out.endsWith(ToolSyntax.ASK_LINE))
    }

    @Test
    fun `list lines that are commands go, with their labels`() {
        val answer = "Done! Your reminder is set for 9:00 every day.\n\n" +
            "- To pause: scheduled_task_manage id=8c1f2 action=pause\n" +
            "- To delete: `scheduled_task_delete id=8c1f2`\n"
        val out = ToolSyntax.plain(answer, names)
        assertEquals("Done! Your reminder is set for 9:00 every day.\n\n${ToolSyntax.ASK_LINE}", out)
    }

    @Test
    fun `call syntax counts as a command`() {
        val out = ToolSyntax.plain("Saved. You can list them with automation_list().", names)
        assertEquals("Saved.\n\n${ToolSyntax.ASK_LINE}", out)
    }

    @Test
    fun `no second ask line when the answer already says to ask`() {
        val answer = "It is set. Run `scheduled_task_manage id=1 action=pause` to pause, or just ask me."
        val out = ToolSyntax.plain(answer, names)
        assertEquals("It is set.\n\n${ToolSyntax.ASK_LINE}", out)
        val kept = ToolSyntax.plain("It is set. Just ask me to pause it. Or `scheduled_task_manage id=1`.", names)
        assertEquals("It is set. Just ask me to pause it.", kept)
    }

    @Test
    fun `plain answers and other words are unchanged`() {
        val plain = "Your reminder is set for 9:00 every day. You can pause it under Scheduled Tasks, or just ask me."
        assertEquals(plain, ToolSyntax.plain(plain, names))
        // A word that is no tool name, and key=value text in a normal answer.
        val code = "In your config, set `retries=3` and timeout=30."
        assertEquals(code, ToolSyntax.plain(code, names))
        // A bare mention without command syntax stays (narrow on purpose).
        val mention = "I used scheduled_task_create to set it up."
        assertEquals(mention, ToolSyntax.plain(mention, names))
    }

    @Test
    fun `an answer that is only a command is left as it is`() {
        val only = "`scheduled_task_manage id=1 action=pause`"
        assertEquals(only, ToolSyntax.plain(only, names))
    }
}
