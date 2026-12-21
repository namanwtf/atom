package atom.device.tools

import atom.core.tool.Risk
import atom.core.tool.ToolResult
import atom.device.switches.GatedTool
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** A plain timed wait takes no phone control (no capsule, glow or result card, no blocking other runs). */
class WaitPhoneUiTest {
    private fun args(vararg pairs: Pair<String, Any>) =
        JsonObject(pairs.associate { (k, v) -> k to if (v is Number) JsonPrimitive(v) else JsonPrimitive(v.toString()) })

    @Test
    fun onlyWaitsThatWatchTheScreenDriveIt() {
        assertFalse(waitWatchesScreen(args("seconds" to 10)))
        assertFalse(waitWatchesScreen(args("seconds" to 10, "text" to " ")))
        assertTrue(waitWatchesScreen(args("text" to "Sent")))
        assertTrue(waitWatchesScreen(args("app" to "Clock", "timeout_s" to 20)))
    }

    @Test
    fun theDecisionSurvivesTheWrappers() {
        val wait = SimpleTool("wait", "Wait", Risk.Read, JsonObject(emptyMap()), usesPhoneUi = true, phoneUiFor = ::waitWatchesScreen) { _, _ -> ToolResult.ok("") }
        for (tool in listOf(wait, UiTools.ScreenTool(wait), GatedTool(wait, emptySet()))) {
            assertTrue(tool.usesPhoneUi, "still listed as a phone UI tool")
            assertFalse(tool.usesPhoneUiFor(args("seconds" to 3)))
            assertTrue(tool.usesPhoneUiFor(args("text" to "Done")))
        }
    }

    @Test
    fun aFullWaitIsNotCutOffByTheUsualToolLimit() {
        val wait = SimpleTool("wait", "Wait", Risk.Read, JsonObject(emptyMap()), timeoutMs = WAIT_LIMIT_MS) { _, _ -> ToolResult.ok("") }
        for (tool in listOf(wait, UiTools.ScreenTool(wait), GatedTool(wait, emptySet()))) {
            assertTrue((tool.timeoutMs ?: 0) > 60_000, "the 60 s wait has room to finish (${tool.timeoutMs})")
        }
    }

    @Test
    fun otherToolsKeepTheirFlag() {
        val tap = SimpleTool("tap", "Tap", Risk.Act, JsonObject(emptyMap()), usesPhoneUi = true) { _, _ -> ToolResult.ok("") }
        assertTrue(tap.usesPhoneUiFor(args("id" to "n1")))
        val read = SimpleTool("read_file", "Read", Risk.Read, JsonObject(emptyMap())) { _, _ -> ToolResult.ok("") }
        assertFalse(read.usesPhoneUiFor(args()))
    }
}
