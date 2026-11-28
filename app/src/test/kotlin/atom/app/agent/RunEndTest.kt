package atom.app.agent

import atom.app.data.Conversation
import atom.ui.feature.RunPhase
import atom.ui.feature.RunSource
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** A finished run publishes how it ended: result notifications, "Hey ATOM" and problem reports read these. */
class RunEndTest {
    private val running = LiveRun(
        runId = "r1",
        conversation = Conversation.empty("c1", 0),
        source = RunSource.Chat,
        phase = RunPhase.Running,
        turnStart = 0,
        startedAt = 0,
        currentTool = "tap",
        compacting = true,
    )
    private val saved = Conversation.empty("c1", 0).copy(title = "Saved")

    @Test
    fun completedRunCarriesItsOutcomeAndAnswer() {
        val done = RunEnd(RunOutcome.Completed, null, "OK").applyTo(running, saved)
        assertEquals(RunOutcome.Completed, done.outcome)
        assertEquals("OK", done.finalText)
        assertEquals(RunPhase.Done, done.phase)
        assertEquals("Saved", done.conversation.title)
        assertNull(done.currentTool)
        assertEquals(false, done.compacting)
    }

    @Test
    fun failedRunCarriesItsError() {
        val failed = RunEnd(RunOutcome.Failed, "The connection to the model was lost.", null).applyTo(running, saved)
        assertEquals(RunOutcome.Failed, failed.outcome)
        assertEquals("The connection to the model was lost.", failed.error)
        assertEquals(RunPhase.Failed, failed.phase)
    }

    @Test
    fun limitsCountAsDoneAndStopAsCancelled() {
        assertEquals(RunPhase.Done, RunEnd(RunOutcome.StepLimit, null, null).applyTo(running, saved).phase)
        assertEquals(RunPhase.Done, RunEnd(RunOutcome.OutputLimit, null, null).applyTo(running, saved).phase)
        val stopped = RunEnd(RunOutcome.Cancelled, null, null).applyTo(running, saved)
        assertEquals(RunPhase.Cancelled, stopped.phase)
        assertEquals(RunOutcome.Cancelled, stopped.outcome)
    }

    @Test
    fun runThatEndedBeforeItsConversationWasReady() {
        val stopped = RunEnd(RunOutcome.Cancelled, null, null).applyEarly(running)
        assertEquals(RunPhase.Cancelled, stopped.phase)
        assertEquals(RunOutcome.Cancelled, stopped.outcome)
        val failed = RunEnd(RunOutcome.Failed, "No model selected", null).applyEarly(running)
        assertEquals(RunPhase.Failed, failed.phase)
        assertEquals("No model selected", failed.error)
    }
}
