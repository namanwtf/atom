package atom.core

import atom.core.agent.ActionLedger
import atom.core.agent.TaskStatus
import atom.core.agent.TaskVerdict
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

class VerificationTest {
    private class T(name: String, override val risk: Risk, override val usesPhoneUi: Boolean = false) : Tool {
        override val spec = ToolSpec(name, name, schema())
        override suspend fun run(args: JsonObject, ctx: ToolContext) = ToolResult.ok("")
    }

    private val tap = T("tap", Risk.Act, usesPhoneUi = true)
    private val readScreen = T("read_screen", Risk.Read, usesPhoneUi = true)
    private val webSearch = T("web_search", Risk.Read)
    private val setToggle = T("set_toggle", Risk.Act)
    private val scroll = T("scroll", Risk.Act, usesPhoneUi = true)

    private val missed = ToolResult.ok("Outcome: submitted, unconfirmed. Tapped n12 \"Save\"; screen settled; foreground: com.x. Nothing visibly changed.")
    private val landed = ToolResult.ok("Outcome: done. Tapped n14 \"Save\"; screen settled; foreground: com.x.")

    @Test
    fun readsTheOutcomeFromTheWording() {
        assertEquals(ActionOutcome.Confirmed, Verification.infer(landed))
        assertEquals(ActionOutcome.Unconfirmed, Verification.infer(missed))
        assertEquals(ActionOutcome.Confirmed, Verification.infer(ToolResult.ok("Wi-Fi: off → on (verified via system settings)")))
        assertEquals(ActionOutcome.Unconfirmed, Verification.infer(ToolResult.ok("Wi-Fi: off → on requested, unconfirmed (it still reads off)")))
        assertEquals(ActionOutcome.Confirmed, Verification.infer(ToolResult.ok("Alarm 07:00 set (verified: it is now the next alarm, Sat 07:00).")))
        assertEquals(ActionOutcome.Confirmed, Verification.infer(ToolResult.ok("Bluetooth: already on; nothing changed")))
        // Plain results and errors are not tracked as checked or unchecked.
        assertNull(Verification.infer(ToolResult.ok("Timer for 10 min started.")))
        assertNull(Verification.infer(ToolResult.error("Unknown element id 'n9'.")))
    }

    @Test
    fun labelsAStepFromItsResultWithoutElementIds() {
        assertEquals("Tapped \"Save\"", Verification.label(missed, "tap"))
        assertEquals("Wi-Fi: off → on requested, unconfirmed (it still reads off)", Verification.label(ToolResult.ok("Wi-Fi: off → on requested, unconfirmed (it still reads off)"), "set_toggle"))
        assertEquals("tap", Verification.label(ToolResult.ok(""), "tap"))
    }

    @Test
    fun tappingSendByHandFinishesAnUnconfirmedSendMessage() {
        val send = T("send_message", Risk.Act, usesPhoneUi = true)
        val unsent = ToolResult("Outcome: submitted, unconfirmed. Tapped Send for \"hi\" to Sam in Messages, but the message was not seen in the chat.", outcome = ActionOutcome.Unconfirmed)
        val ledger = ActionLedger()
        ledger.record("send_message", send, unsent)
        // Another tap that worked does not count; the Send button does.
        ledger.record("tap", tap, landed)
        assertEquals(1, ledger.open().size)
        ledger.record("tap", tap, ToolResult.ok("Outcome: done. Tapped n31 \"Send\"; screen settled; foreground: com.google.android.apps.messaging."))
        assertTrue(ledger.open().isEmpty())
        assertEquals(TaskStatus.Verified, ledger.verdict()?.status)
        // Failed (still in the box) is finished the same way; "Send money" is not a Send button.
        val failed = ActionLedger()
        failed.record("send_message", send, ToolResult("Outcome: failed. Tapped Send, still in the box.", isError = true, outcome = ActionOutcome.Failed))
        failed.record("tap", tap, ToolResult.ok("Outcome: done. Tapped n9 \"Send money\"; screen settled."))
        assertEquals(TaskStatus.Failed, failed.verdict()?.status)
        failed.record("tap", tap, ToolResult.ok("Outcome: done. Tapped \"Send message\"; screen settled."))
        assertEquals(TaskStatus.Verified, failed.verdict()?.status)
    }

    @Test
    fun tappingCallByHandFinishesAnUnconfirmedPhoneCall() {
        val call = T("phone_call", Risk.Act, usesPhoneUi = true)
        val ledger = ActionLedger()
        ledger.record(
            "phone_call", call,
            ToolResult("Outcome: submitted, unconfirmed. Opened the phone app with Sam's number, but no Call button was found.", outcome = ActionOutcome.Unconfirmed),
        )
        ledger.record("tap", tap, ToolResult.ok("Outcome: done. Tapped n4 \"Call log\"; screen settled."))
        assertEquals(1, ledger.open().size)
        ledger.record("tap", tap, ToolResult.ok("Outcome: done. Tapped n7 \"SIM 1\"; screen settled."))
        assertTrue(ledger.open().isEmpty())
        assertEquals(TaskStatus.Verified, ledger.verdict()?.status)
    }

    @Test
    fun anUnconfirmedTapStaysOpenUntilARetryWorks() {
        val ledger = ActionLedger()
        ledger.record("tap", tap, missed)
        assertEquals(listOf("Tapped \"Save\""), ledger.open().map { it.label })
        // Reads settle nothing: a tap that changed nothing on screen is not shown done by a second look.
        ledger.record("web_search", webSearch, ToolResult.ok("results"))
        ledger.record("read_screen", readScreen, ToolResult.ok("app: com.x"))
        assertEquals(1, ledger.open().size)
        // A confirmed action of another tool does not confirm the tap either.
        ledger.record("set_toggle", setToggle, ToolResult("Wi-Fi: off → on (verified)", outcome = ActionOutcome.Confirmed))
        assertEquals(1, ledger.open().size)
        // The tap tried again and it worked.
        ledger.record("tap", tap, landed)
        assertTrue(ledger.open().isEmpty())
    }

    @Test
    fun aTapRefusedOnAtomsOwnScreenIsNotAFailedStep() {
        // Phone test zh: taps in ATOM's own chat were refused, then "Could not confirm: tap did not work" sent the
        // model back to tap again instead of ending its finished task.
        val ledger = ActionLedger()
        ledger.record("tap", tap, ToolResult.error(Verification.OWN_SCREEN_NOTE))
        ledger.record("type_text", tap, ToolResult.error(Verification.OWN_SCREEN_NOTE))
        assertTrue(ledger.open().isEmpty())
        assertNull(ledger.verdict())
    }

    @Test
    fun aScreenActionThatFailedStaysOpenUntilAnotherWayWorks() {
        val ledger = ActionLedger()
        ledger.record("tap", tap, ToolResult.error("Unknown element id 'network-internet'. Ids come from the latest read_screen only."))
        assertEquals(listOf("tap did not work (Unknown element id 'network-internet')"), ledger.open().map { it.label })
        assertEquals(TaskStatus.NotVerified, ledger.verdict()!!.status)
        // Errors of tools that do not drive the screen say nothing about it.
        val other = ActionLedger().apply { record("set_toggle", setToggle, ToolResult.error("bad arguments")) }
        assertNull(other.verdict())
        // A scroll that worked only moved the list (E2E v1: tap n58 failed, a scroll, then the answer): still open.
        ledger.record("scroll", scroll, ToolResult("Outcome: done. Scrolled down; screen settled; foreground: com.android.settings.", outcome = ActionOutcome.Confirmed))
        assertEquals(listOf("tap did not work (Unknown element id 'network-internet')"), ledger.open().map { it.label })
        assertEquals(TaskStatus.NotVerified, ledger.verdict()!!.status)
        // Any other confirmed action after it: the model found another way.
        ledger.record("set_toggle", setToggle, ToolResult("Wi-Fi: off → on (verified)", outcome = ActionOutcome.Confirmed))
        assertTrue(ledger.open().isEmpty())
        assertEquals(TaskStatus.Verified, ledger.verdict()!!.status)
    }

    @Test
    fun theVerdictFromTheActionChecks() {
        val none = ActionLedger()
        none.record("web_search", webSearch, ToolResult.ok("x"))
        assertNull(none.verdict(), "no phone action, no verdict")

        val open = ActionLedger().apply { record("tap", tap, missed) }
        val v = open.verdict()!!
        assertEquals(TaskStatus.NotVerified, v.status)
        assertEquals("Could not confirm: Tapped \"Save\"", v.evidence)

        val failed = ActionLedger().apply { record("set_toggle", setToggle, ToolResult("NFC: still off; could not set on", isError = true, outcome = ActionOutcome.Failed)) }
        assertEquals(TaskStatus.Failed, failed.verdict()!!.status)

        val good = ActionLedger().apply { record("tap", tap, missed); record("tap", tap, landed) }
        assertEquals(TaskVerdict(TaskStatus.Verified, "Tapped \"Save\""), good.verdict())
    }

    @Test
    fun parsesTheFinalCheckReply() {
        assertEquals(TaskVerdict(TaskStatus.Verified, "the Network & internet page is open"), Verification.parse("VERIFIED: the Network & internet page is open."))
        assertEquals(TaskStatus.NotVerified, Verification.parse("NOT VERIFIED: no alarm at 7:00 in the list")!!.status)
        assertEquals(TaskStatus.NotVerified, Verification.parse("**Not verified** - still on the main page")!!.status)
        assertEquals(TaskStatus.Failed, Verification.parse("Let me look.\nFAILED: Settings did not open")!!.status)
        assertNull(Verification.parse("The task looks complete to me."))
    }

    @Test
    fun theFinalCheckCanOnlyLowerTheVerdict() {
        val verified = TaskVerdict(TaskStatus.Verified, "Tapped \"Save\"")
        val notVerified = TaskVerdict(TaskStatus.NotVerified, "Could not confirm: Tapped \"Save\"")
        val failed = TaskVerdict(TaskStatus.Failed, "Settings did not open")
        assertEquals(verified, Verification.combine(verified, null))
        assertEquals(notVerified, Verification.combine(notVerified, TaskVerdict(TaskStatus.Verified, "looks fine")))
        assertEquals(failed, Verification.combine(verified, failed))
        assertEquals(failed, Verification.combine(notVerified, failed))
        assertEquals(TaskStatus.Verified, Verification.combine(verified, TaskVerdict(TaskStatus.Verified, "page open"))!!.status)
    }

    @Test
    fun anAnswerThatAlreadySaysItCouldNotConfirmGetsNoNote() {
        assertTrue(Verification.acknowledges("I tapped Save but couldn't confirm it worked."))
        assertTrue(Verification.acknowledges("The change is unconfirmed."))
        assertTrue(Verification.acknowledges("I could not verify that the alarm was set."))
        assertFalse(Verification.acknowledges("Done! Your alarm is set for 7:00."))
        assertEquals("Could not confirm: Tapped \"Save\".", Verification.note(TaskVerdict(TaskStatus.NotVerified, "Could not confirm: Tapped \"Save\"")))
        assertEquals("Not verified: still on the main page.", Verification.note(TaskVerdict(TaskStatus.NotVerified, "still on the main page")))
        assertEquals("", Verification.note(TaskVerdict(TaskStatus.Verified, "x")))
    }

    @Test
    fun theSameActionWithNoEffectAgainAndAgainIsCounted() {
        val ledger = ActionLedger()
        val retried = ToolResult.ok("Outcome: submitted, unconfirmed. Tapped n5, then as a touch (Tapped n5 by touch at (540,885)); neither changed the screen; screen settled.")
        assertEquals("Tapped", Verification.label(retried, "tap"))
        ledger.record("tap", tap, retried, """{"id": "n5 "}""")
        ledger.record("tap", tap, retried, """{"id":"n5 "}""")
        assertEquals(2, ledger.sameUnconfirmed())
        ledger.record("tap", tap, missed, """{"id": "n7"}""")
        assertEquals(1, ledger.sameUnconfirmed(), "another element is another try")
        ledger.record("tap", tap, retried, """{"id": "n5 "}""")
        assertEquals(3, ledger.sameUnconfirmed())
        ledger.record("tap", tap, landed, """{"id": "n9"}""")
        assertEquals(0, ledger.sameUnconfirmed())
    }
}
