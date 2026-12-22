package atom.core

import atom.core.agent.ActionLedger
import atom.core.agent.TaskStatus
import atom.core.agent.Verification
import atom.core.llm.ToolSpec
import atom.core.tool.ActionOutcome
import atom.core.tool.Risk
import atom.core.tool.Tool
import atom.core.tool.ToolContext
import atom.core.tool.ToolResult
import atom.core.tool.schema
import kotlinx.serialization.json.JsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Phone test zq, run 51143376983 ("Call 5551234", a slow machine): the model first sent a message (turned back to a
 * call), called phone_call (the call started, the call screen not seen yet), tapped ids from an old screen, tapped
 * "End call" on its own call and tapped ATOM's own screen twice. Its answer ended "Could not confirm: send_message did
 * not work (Nothing was sent); Started a call…; tap did not work (Unknown element id 'call:5551234')".
 */
class KeepCallTest {
    private class T(name: String, override val risk: Risk = Risk.Act) : Tool {
        override val spec = ToolSpec(name, name, schema())
        override val usesPhoneUi = true
        override suspend fun run(args: JsonObject, ctx: ToolContext) = ToolResult.ok("")
    }

    private val send = T("send_message")
    private val call = T("phone_call")
    private val tap = T("tap")
    private val read = T("read_screen", Risk.Read)

    private val steered = ToolResult.error("Nothing was sent. The user asked for a call, not a message: call phone_call with to=\"5551234\" instead.")
    private val started = ToolResult(
        "Outcome: submitted, unconfirmed. Started a call to 5551234, but the call screen was not seen yet. Call read_screen to check; do not call again unless no call started.",
        outcome = ActionOutcome.Unconfirmed,
    )
    private val inCall = "app: com.google.android.dialer\nn3 \"5551234\" (540,400)\nn10 Button \"End call\" (540,2100) click"
    private val oldIdWithScreen = ToolResult.error(
        "Unknown element id 'call:5551234'. Ids come from the latest read_screen only; call read_screen again.  The screen now (fresh ids; use these, no need to call read_screen): $inCall",
    )
    private val oldId = ToolResult.error("Unknown element id 'n10'. Ids come from the latest read_screen only; call read_screen again.")

    @Test fun theZqRunEndsVerifiedOnceTheCallScreenIsSeenAndTheRefusalsAreNotSteps() {
        val l = ActionLedger()
        l.record("send_message", send, steered, "{\"to\":\"5551234\"}")
        assertFalse(l.acted)
        l.record("phone_call", call, started, "{\"to\":\"5551234\"}")
        l.record("tap", tap, oldIdWithScreen, "{\"id\":\"call:5551234\"}")
        l.record("tap", tap, oldId, "{\"id\":\"n10\"}")
        l.record("tap", tap, oldIdWithScreen, "{\"id\":\"call:5551234\"}")
        l.record("tap", tap, ToolResult.error(Verification.HANG_UP_NOTE), "{\"id\":\"n10\"}")
        l.record("tap", tap, ToolResult.error(Verification.OWN_SCREEN_NOTE), "{\"id\":\"call:5551234\"}")
        l.record("tap", tap, ToolResult.error(Verification.OWN_SCREEN_NOTE), "{\"id\":\"call:5551234\"}")
        assertEquals(emptyList(), l.open().map { it.label })
        val v = l.verdict()!!
        assertEquals(TaskStatus.Verified, v.status)
        assertEquals("the call screen is showing", v.evidence)
        assertEquals("", Verification.note(v))
    }

    @Test fun aScreenReadShowingTheCallSettlesIt() {
        val l = ActionLedger()
        l.record("phone_call", call, started, "{\"to\":\"5551234\"}")
        assertEquals(TaskStatus.NotVerified, l.verdict()!!.status)
        l.record("read_screen", read, ToolResult.ok(inCall))
        assertEquals(TaskStatus.Verified, l.verdict()!!.status)
        // A view id says it too.
        val m = ActionLedger()
        m.record("phone_call", call, started, "{\"to\":\"5551234\"}")
        m.record("read_screen", read, ToolResult.ok("app: com.samsung.android.incallui\nn4 ImageButton #endCallButton (540,2100) click"))
        assertEquals(TaskStatus.Verified, m.verdict()!!.status)
    }

    @Test fun theMessageTurnedBackToACallIsNotAFailedStep() {
        val l = ActionLedger()
        l.record("send_message", send, steered, "{}")
        assertNull(l.verdict())
    }

    @Test fun aCallScreenWithoutACallStartedByThisRunSettlesNothing() {
        val l = ActionLedger()
        l.record("tap", tap, oldId, "{\"id\":\"n9\"}")
        l.record("read_screen", read, ToolResult.ok(inCall))
        assertEquals(1, l.open().size)
        assertNull(l.callOn)
    }

    @Test fun aFailedTapAfterTheCallWasSeenStaysOpen() {
        // "Call Sam and put it on speaker": the speaker tap that failed after the call screen showed is still reported.
        val l = ActionLedger()
        l.record("phone_call", call, started, "{\"to\":\"Sam\"}")
        l.record("read_screen", read, ToolResult.ok(inCall))
        l.record("tap", tap, oldId, "{\"id\":\"n12\"}")
        assertEquals(TaskStatus.NotVerified, l.verdict()!!.status)
        assertTrue(l.verdict()!!.evidence.startsWith("Could not confirm: tap did not work"))
    }

    @Test fun showsCallOnReadsLabelsAndIdsButNotOtherWords() {
        assertTrue(Verification.showsCallOn(inCall))
        assertTrue(Verification.showsCallOn("n2 \"Hang up\" (1,1) click"))
        assertTrue(Verification.showsCallOn("n2 ImageButton #incall_end_call (1,1) click"))
        assertTrue(Verification.showsCallOn(Verification.HANG_UP_NOTE))
        assertFalse(Verification.showsCallOn("n2 \"Weekend call notes\" (1,1)"))
        assertFalse(Verification.showsCallOn("n2 \"Call\" (1,1) click"))
    }
}
