package atom.app.agent

import atom.app.data.Conversation
import atom.ui.feature.RunPhase

/**
 * How a run ended, as [TaskRunner] publishes it on its [LiveRun]. It is built from the run's own state before
 * the live entry is updated. Inside `updateRun { copy(...) }` the names outcome, error and finalText would resolve
 * to the old LiveRun's own (still null) values. That once kept every finished run at outcome null, so no result
 * notification, no error for a failed "Hey ATOM" command and "Outcome: null" in problem reports.
 */
internal data class RunEnd(val outcome: RunOutcome?, val error: String?, val finalText: String?) {
    /** Failed and stopped runs show as such; everything else (done, step or output limit) counts as done. */
    val phase: RunPhase
        get() = when (outcome) {
            RunOutcome.Failed -> RunPhase.Failed
            RunOutcome.Cancelled -> RunPhase.Cancelled
            else -> RunPhase.Done
        }

    /** The run after it finished normally, showing [conversation] (the saved turn). */
    fun applyTo(run: LiveRun, conversation: Conversation): LiveRun = run.copy(
        conversation = conversation,
        stream = StreamState(),
        phase = phase,
        outcome = outcome,
        error = error,
        finalText = finalText,
        pending = null,
        currentTool = null,
        hostedTool = null,
        retry = null,
        compacting = false,
    )

    /** The run after it ended before its conversation was set up: stopped, or else failed. */
    fun applyEarly(run: LiveRun): LiveRun = run.copy(
        phase = if (outcome == RunOutcome.Cancelled) RunPhase.Cancelled else RunPhase.Failed,
        outcome = outcome,
        error = error,
    )
}
