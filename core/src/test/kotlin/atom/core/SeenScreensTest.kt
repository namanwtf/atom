package atom.core

import atom.core.agent.SeenScreens
import atom.core.llm.ToolCall
import atom.core.tool.ToolResult
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SeenScreensTest {
    private val read = ToolCall("r", "read_screen", """{"screenshot":true}""")
    private val back = ToolCall("b", "global_action", """{"action":"back"}""")
    private val open = ToolCall("o", "open_app", """{"app":"org.fossify.notes"}""")

    // The two Notes screens the benchmark run (b18, run 52745078445) went round after the note was already deleted.
    private fun notes(keyboard: Boolean, x: Int = 657) = ToolResult.ok(
        "app: org.fossify.notes  screen: 1080x2400" + (if (keyboard) "  keyboard: open" else "") + "\n" +
            "n1 Button desc=\"Search\" ($x,211) click\n" +
            "n2 Button desc=\"Open note\" (784,211) click\n" +
            "  n3 Input \"General note\" (540,900) edit\n" +
            "Screenshot 486x1080 attached",
    )

    private val list = ToolResult.ok(
        "app: org.fossify.notes  screen: 1080x2400\n" +
            "n1 \"Open note\" (297,882)\n" +
            "n2 \"General note\" (321,1019) click long\n" +
            "n3 \"Recipes · dal, rice\" (759,1055) click long",
    )

    @Test
    fun goingRoundTheSameScreensGetsANudgeThenEnds() {
        val g = SeenScreens()
        assertNull(g.after(listOf(open, read), listOf(ToolResult.ok("Opened"), notes(true))).nudge, "a first screen is new")
        assertNull(g.after(listOf(read), listOf(list)).nudge, "so is the note list")
        val verdicts = (1..12).map { i ->
            // Keyboard up or down, a slightly different position: still the same screen.
            if (i % 2 == 0) g.after(listOf(back, read), listOf(ToolResult.ok("Performed back"), notes(i % 4 == 0, 650 + i)))
            else g.after(listOf(read), listOf(list))
        }
        val nudges = verdicts.mapIndexedNotNull { i, v -> v.nudge?.let { i + 1 } }
        assertEquals(listOf(SeenScreens.NUDGE_AT), nudges, "one nudge, at the 5th step that showed nothing new")
        assertTrue(verdicts[SeenScreens.NUDGE_AT - 1].nudge!!.contains("finish now"))
        assertFalse(verdicts.dropLast(1).any { it.stuck })
        assertTrue(verdicts.last().stuck, "the 12th such step ends the run")
    }

    @Test
    fun aNewScreenStartsAgain() {
        val g = SeenScreens()
        g.after(listOf(read), listOf(notes(false)))
        repeat(SeenScreens.NUDGE_AT - 1) { assertNull(g.after(listOf(read), listOf(notes(false))).nudge) }
        assertNull(g.after(listOf(read), listOf(list)).nudge, "a screen not seen before is progress")
        repeat(SeenScreens.NUDGE_AT - 1) { assertNull(g.after(listOf(read), listOf(notes(false))).nudge) }
        assertNotNull(g.after(listOf(read), listOf(list)).nudge)
    }

    @Test
    fun aChangedValueIsANewScreen() {
        val g = SeenScreens()
        // Tapping "+" on a number and reading it each time: every read shows a new value, so it is progress.
        for (i in 1..30) {
            val v = g.after(listOf(read), listOf(ToolResult.ok("app: settings  screen: 1080x2400\nn1 \"Font size $i\" (540,300)\nn2 Button \"+\" (900,300) click")))
            assertNull(v.nudge)
            assertFalse(v.stuck)
        }
    }

    @Test
    fun atomsOwnScreenAndStepsWithoutAReadDoNotCount() {
        val g = SeenScreens(ownPackage = "io.github.namanwtf.atom")
        g.after(listOf(read), listOf(notes(false)))
        repeat(40) { i ->
            // ATOM's status line changes every step: those reads are left out, not taken for new screens...
            val own = g.after(listOf(read), listOf(ToolResult.ok("app: io.github.namanwtf.atom  screen: 1080x2400\nn1 \"Working · step $i\" (370,271)")))
            // ...and a step with no screen read, or a wait, says nothing either way.
            val none = g.after(listOf(back), listOf(ToolResult.ok("Performed back")))
            val wait = g.after(listOf(ToolCall("w", "wait", """{"seconds":5}""")), listOf(ToolResult.ok("Waited")))
            assertNull(own.nudge ?: none.nudge ?: wait.nudge)
        }
        assertNull(g.after(listOf(read), listOf(notes(false))).nudge, "one quiet step so far")
    }

    @Test
    fun theSignatureKeepsTheOutlineOnly() {
        val a = SeenScreens.signature(notes(true, 600).text)
        val b = SeenScreens.signature(notes(false, 700).text)
        assertEquals(a, b, "keyboard, positions, ids and the screenshot note are left out")
        assertTrue(a!!.startsWith("org.fossify.notes\n"))
        assertNull(SeenScreens.signature("Accessibility service is not connected."))
        val g = SeenScreens()
        repeat(20) { assertNull(g.after(listOf(read), listOf(ToolResult.error("UI dump failed."))).nudge, "errors are not reads") }
    }
}
