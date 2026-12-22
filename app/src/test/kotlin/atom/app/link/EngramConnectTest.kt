package atom.app.link

import atom.app.link.EngramConnect.Action
import atom.app.link.EngramConnect.Card
import atom.app.link.EngramConnect.Problem
import atom.app.link.EngramConnect.State
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class EngramConnectTest {
    private val ok = EngramMemory.Reply.Ok(JsonObject(emptyMap()))
    private fun failed(code: Int, name: String, approve: String? = null) =
        EngramMemory.Reply.Failed(code, name, name, approve?.let { "memory.read.general" }, approve)

    private val approveAction = "io.github.namanwtf.engram.action.APPROVE_LINK"

    /** Records what one tap did: decisions in ATOM, reads, and every Engram approval screen with its answer. */
    private class Phone(private val replies: MutableList<EngramMemory.Reply>, private val answers: Map<String, Boolean> = emptyMap()) : EngramConnect.Steps {
        var allowedInAtom = 0
        var probes = 0
        val approvals = mutableListOf<String>()

        override fun allowInAtom() { allowedInAtom++ }
        override suspend fun probe(): EngramMemory.Reply { probes++; return replies.removeAt(0) }
        override suspend fun approve(action: String, dataClass: String): Boolean {
            approvals += dataClass
            return answers[dataClass] ?: false
        }
    }

    @Test fun withoutEngramThereIsNoCardAnywhere() {
        for (setup in listOf(true, false)) {
            assertNull(EngramConnect.card(installed = false, connected = false, declined = false, state = State.Idle, setup = setup))
            assertNull(EngramConnect.card(installed = false, connected = true, declined = false, state = State.Idle, setup = setup))
        }
    }

    @Test fun engramNotConnectedShowsOneConnectButton() {
        for (setup in listOf(true, false)) {
            val card = assertNotNull(EngramConnect.card(installed = true, connected = false, declined = false, state = State.Idle, setup = setup))
            assertEquals(Card.Offer, card)
            assertEquals(Action.Connect, card.action)
        }
    }

    @Test fun onceConnectedTheHomeCardGoesAndSetupSaysConnected() {
        assertNull(EngramConnect.card(installed = true, connected = true, declined = false, state = State.Idle, setup = false))
        assertNull(EngramConnect.card(installed = true, connected = false, declined = false, state = State.Connected, setup = false))
        val setup = assertNotNull(EngramConnect.card(installed = true, connected = true, declined = false, state = State.Idle, setup = true))
        assertEquals(Card.Done, setup)
        assertNull(setup.action)
    }

    @Test fun someoneWhoSaidNoToEngramIsNotNudgedOnTheHome() {
        assertNull(EngramConnect.card(installed = true, connected = false, declined = true, state = State.Idle, setup = false))
        assertEquals(Card.Offer, EngramConnect.card(installed = true, connected = false, declined = true, state = State.Idle, setup = true))
    }

    @Test fun whileConnectingTheCardHasNoButton() {
        for (setup in listOf(true, false)) {
            val card = assertNotNull(EngramConnect.card(installed = true, connected = false, declined = false, state = State.Working, setup = setup))
            assertEquals(Card.Working, card)
            assertNull(card.action)
        }
    }

    @Test fun eachProblemHasOneFixButton() {
        assertEquals(Action.OpenEngram, Card.Trouble(Problem.Locked).action)
        assertEquals(Action.OpenEngram, Card.Trouble(Problem.TurnedOff).action)
        assertEquals(Action.Connect, Card.Trouble(Problem.NotAllowed).action)
        assertEquals(Action.Connect, Card.Trouble(Problem.NoAnswer).action)
        // A problem shows on the home too, so the fix is where the person tapped.
        assertEquals(
            Card.Trouble(Problem.Locked),
            EngramConnect.card(installed = true, connected = false, declined = false, state = State.Failed(Problem.Locked), setup = false),
        )
    }

    @Test fun engramsAnswersReadAsPlainOutcomes() {
        assertEquals(State.Connected, EngramConnect.outcome(ok))
        assertEquals(State.Failed(Problem.Locked), EngramConnect.outcome(failed(-32001, "locked")))
        assertEquals(State.Failed(Problem.TurnedOff), EngramConnect.outcome(failed(-32002, "not_allowed")))
        assertEquals(State.Failed(Problem.TurnedOff), EngramConnect.outcome(failed(-32013, "user_disabled")))
        assertEquals(State.Failed(Problem.NotAllowed), EngramConnect.outcome(failed(-32003, "approval_required", approveAction)))
        assertEquals(State.Failed(Problem.NoAnswer), EngramConnect.outcome(failed(-32010, "not_available")))
        assertEquals(State.Failed(Problem.NoAnswer), EngramConnect.outcome(failed(-32006, "busy")))
    }

    @Test fun releaseAtomConnectsInOneTapWithNoScreenInEngram() = runTest {
        // ATOM's release build is on Engram's own allowlist: the read just works.
        val phone = Phone(mutableListOf(ok))
        assertEquals(State.Connected, EngramConnect.connect(phone))
        assertEquals(1, phone.allowedInAtom)
        assertEquals(1, phone.probes)
        assertEquals(emptyList<String>(), phone.approvals)
    }

    @Test fun anAtomEngramDoesNotKnowGetsEngramsOwnApprovalAndNothingMoreFromAtom() = runTest {
        // One tap in ATOM, then Engram's approval: reading first, then saving. Nothing else is asked in ATOM.
        val phone = Phone(
            mutableListOf(failed(-32003, "approval_required", approveAction), ok),
            answers = mapOf(EngramConnect.READ to true, EngramConnect.WRITE to true),
        )
        assertEquals(State.Connected, EngramConnect.connect(phone))
        assertEquals(1, phone.allowedInAtom)
        assertEquals(listOf(EngramConnect.READ, EngramConnect.WRITE), phone.approvals)
        assertEquals(2, phone.probes)
    }

    @Test fun notNowInEngramIsAPlainProblemWithConnectToAskAgain() = runTest {
        val phone = Phone(mutableListOf(failed(-32003, "approval_required", approveAction)))
        val state = EngramConnect.connect(phone)
        assertEquals(State.Failed(Problem.NotAllowed), state)
        assertEquals(listOf(EngramConnect.READ), phone.approvals) // saving is not asked after a no
        assertEquals(1, phone.probes)
    }

    @Test fun readingAllowedWithoutSavingStillConnects() = runTest {
        val phone = Phone(
            mutableListOf(failed(-32003, "approval_required", approveAction), ok),
            answers = mapOf(EngramConnect.READ to true),
        )
        assertEquals(State.Connected, EngramConnect.connect(phone))
    }

    @Test fun aLockedEngramOpensNoApprovalAndSaysToUnlockIt() = runTest {
        val phone = Phone(mutableListOf(failed(-32001, "locked")))
        assertEquals(State.Failed(Problem.Locked), EngramConnect.connect(phone))
        assertEquals(emptyList<String>(), phone.approvals)
    }

    @Test fun anApprovalAnswerWithoutItsScreenIsNotAnswered() = runTest {
        // -32003 without approveAction gives ATOM no screen to open: the card says so instead of guessing one.
        val phone = Phone(mutableListOf(failed(-32003, "approval_required", approve = null)))
        assertEquals(State.Failed(Problem.NotAllowed), EngramConnect.connect(phone))
        assertEquals(emptyList<String>(), phone.approvals)
    }
}
