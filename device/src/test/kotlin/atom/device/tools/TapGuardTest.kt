package atom.device.tools

import atom.core.tool.ApprovalRequest
import atom.core.tool.Risk
import atom.core.tool.ToolResult
import atom.device.switches.asksBeforeTaps
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** A tool's per-call guard: calls it flags ask first with its prompt; the rest run as the tool's own risk. */
class TapGuardTest {
    private fun args(id: String) = JsonObject(mapOf("id" to JsonPrimitive(id)))

    private val tool = SimpleTool(
        "tap",
        "Tap",
        Risk.Act,
        JsonObject(emptyMap()),
        guard = { a -> if ((a["id"] as? JsonPrimitive)?.content == "n9") ApprovalRequest("Tap \"Pay\"", "This would make a payment.", alwaysAsk = true) else null },
    ) { _, _ -> ToolResult.ok("") }

    @Test
    fun flaggedCallsAskWithTheirOwnPrompt() {
        assertEquals(Risk.Sensitive, tool.riskFor(args("n9")))
        val request = tool.approvalRequest(args("n9"))
        assertEquals("Tap \"Pay\"", request?.action)
        assertTrue(request?.alwaysAsk == true, "an allow-all grant never skips a payment")
    }

    @Test
    fun ordinaryCallsRunWithoutAsking() {
        assertEquals(Risk.Act, tool.riskFor(args("n3")))
        assertNull(tool.approvalRequest(args("n3")))
    }

    @Test
    fun strictModeStillWrapsTheToolOnce() {
        assertTrue(tool.asksBeforeTaps(confirmAct = true))
    }
}
