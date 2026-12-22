package atom.core.agent

import atom.core.tool.ActionOutcome
import atom.core.tool.Risk
import atom.core.tool.Tool
import atom.core.tool.ToolResult

/** How a phone task ended, as the result card shows it. */
enum class TaskStatus { Verified, NotVerified, Failed }

/** The task-level check: [status] and one line of [evidence] (what was seen, or what could not be confirmed). */
data class TaskVerdict(val status: TaskStatus, val evidence: String)

/** How much checking a run does at its end. Light by default: no model call unless the run acted on the phone. */
data class VerifyPolicy(
    /** Track phone actions and refuse an unchecked "done": the nudge, the note and the verdict. */
    val enabled: Boolean = true,
    /** How often the model is sent back, before its final answer, to check and retry what was not confirmed. */
    val maxNudges: Int = 1,
    /**
     * Ask the model once at the end to compare the request with the final screen and state (one short reply, the
     * run's own tools and prompt so a local model's cache is reused). Off leaves the verdict to the action checks.
     */
    val finalCheck: Boolean = true,
    /** Output room for that one-line reply. */
    val finalCheckTokens: Int = 80,
)

/**
 * The run's phone actions and what each is known to have done. A step stays open while its effect is unconfirmed;
 * it is settled only by a later confirmed call of the same tool (a retry that worked). Reading the screen again does
 * not settle it: an action that changed nothing on screen is not shown done by a second look. A screen action that
 * failed with an error (an element id that does not exist, a refused gesture) is open too, until any later action is
 * confirmed: the model found another way. Scrolling or swiping the view is no other way: it only moves what is shown,
 * often to look for the element the failed tap was after ([Verification.MOVES_ONLY]).
 */
class ActionLedger {
    /** [key] is the call itself (tool and arguments), to tell the same action tried again from a different one. */
    class Step(val tool: String, val label: String, val outcome: ActionOutcome, val error: Boolean = false, val key: String = tool) {
        var settled: Boolean = outcome == ActionOutcome.Confirmed
            internal set
    }

    private val steps = ArrayList<Step>()

    val all: List<Step> get() = steps

    /** True once the run did something on the phone whose outcome is known. */
    val acted: Boolean get() = steps.isNotEmpty()

    /** What showed the call this run started is on (the in-call screen), once it was seen; null until then. */
    var callOn: String? = null
        private set

    fun record(name: String, tool: Tool?, result: ToolResult, arguments: String = "") {
        step(name, tool, result, arguments)
        // Any result that shows the in-call screen (a read, or a failed tap that sent the screen back) shows the call
        // phone_call started is on: that step is done, and so are the screen actions that failed until it was seen.
        if (Verification.showsCallOn(result.text) && steps.any { it.tool == "phone_call" && it.outcome != ActionOutcome.Failed }) {
            steps.filter { !it.settled && (it.tool == "phone_call" || it.error) }.forEach { it.settled = true }
            callOn = "the call screen is showing"
        }
    }

    private fun step(name: String, tool: Tool?, result: ToolResult, arguments: String) {
        if (tool == null || tool.risk == Risk.Read) return
        val key = name + ":" + arguments.filterNot(Char::isWhitespace)
        if (result.isError && result.outcome == null) {
            // Refused before it ran (a tap in ATOM's own chat during a task, a hang-up tap the user did not ask for, a
            // message where the user asked for a call): nothing happened, so nothing to confirm.
            if (Verification.NOT_RUN.any { result.text.startsWith(it) }) return
            // Only screen actions: an error elsewhere (a shell command, a web call) says nothing about the phone.
            if (tool.usesPhoneUi) steps += Step(name, Verification.errorLabel(result, name), ActionOutcome.Failed, error = true, key = key)
            return
        }
        val outcome = result.outcome ?: Verification.infer(result) ?: return
        if (outcome == ActionOutcome.Confirmed) {
            steps.filter {
                it.tool == name || (it.error && name !in Verification.MOVES_ONLY) || Verification.finishes(name, result, it.tool)
            }.forEach { it.settled = true }
        }
        steps += Step(name, Verification.label(result, name), outcome, key = key)
    }

    /**
     * How often the latest step was already made and came back unconfirmed: the same call (tool and arguments) with
     * no effect, again and again. The agent stops a run at [Verification.MAX_SAME_UNCONFIRMED].
     */
    fun sameUnconfirmed(): Int {
        val last = steps.lastOrNull()?.takeIf { !it.settled && it.outcome == ActionOutcome.Unconfirmed } ?: return 0
        return steps.count { !it.settled && it.outcome == ActionOutcome.Unconfirmed && it.key == last.key }
    }

    /** Steps whose effect is still not confirmed, oldest first. */
    fun open(): List<Step> = steps.filter { !it.settled }

    /** The verdict from the action checks alone; null when the run did nothing on the phone. */
    fun verdict(): TaskVerdict? {
        if (!acted) return null
        val open = open()
        open.firstOrNull { it.outcome == ActionOutcome.Failed && !it.error }?.let { return TaskVerdict(TaskStatus.Failed, it.label) }
        if (open.isNotEmpty()) return TaskVerdict(TaskStatus.NotVerified, Verification.couldNotConfirm(open))
        val shown = steps.lastOrNull { it.outcome == ActionOutcome.Confirmed }?.label ?: callOn ?: steps.last().label
        return TaskVerdict(TaskStatus.Verified, shown)
    }
}

/** Wording and parsing for checking phone actions; plain functions so they are easy to test. */
object Verification {
    /**
     * Whether a confirmed [name] call (with [result]) finishes an earlier open [openTool] step by hand: send_message
     * left a text unsent or unconfirmed, and the model then tapped the chat's Send button itself and it worked (or
     * phone_call left the dial pad open, and the model tapped Call).
     */
    fun finishes(name: String, result: ToolResult, openTool: String): Boolean = name == "tap" && when (openTool) {
        "send_message", "send_file" -> TAPPED_SEND.containsMatchIn(result.text)
        // phone_call opened the dial pad (or a SIM choice) and the model tapped Call or the SIM itself.
        "phone_call" -> TAPPED_CALL.containsMatchIn(result.text)
        else -> false
    }

    /** "Tapped "Call"", "Tapped n4 "Dial"", "Tapped "SIM 1"". */
    private val TAPPED_CALL = Regex("""\bTapped\b[^"\n]*"(?:Call|Dial|Voice call|SIM ?\d[^"\n]*)"""", RegexOption.IGNORE_CASE)

    /** "Tapped n12 "Send"", "Tapped "Send message"": a tap on a Send button (not "Send money", which asks first). */
    private val TAPPED_SEND = Regex("""\bTapped\b[^"\n]*"Send(?: (?:message|sms|text|mms))?"""", RegexOption.IGNORE_CASE)

    /** Screen tools that only move what is shown: a confirmed one does not settle a failed action ([ActionLedger]). */
    val MOVES_ONLY: Set<String> = setOf("scroll", "swipe")

    private val DONE = Regex("""^\s*Outcome:\s*done\b""", RegexOption.IGNORE_CASE)
    private val UNCONFIRMED = Regex("""\bunconfirmed\b""", RegexOption.IGNORE_CASE)
    private val VERIFIED = Regex("""\(verified\b|\bverified:""", RegexOption.IGNORE_CASE)
    private val UNCHANGED = Regex("""\balready\b[^.\n]*\bnothing changed\b""", RegexOption.IGNORE_CASE)

    /** The outcome an action's wording states, for tools that do not set [ToolResult.outcome]. Errors are not tracked. */
    fun infer(result: ToolResult): ActionOutcome? {
        if (result.isError) return null
        val t = result.text
        return when {
            DONE.containsMatchIn(t) -> ActionOutcome.Confirmed
            UNCONFIRMED.containsMatchIn(t) -> ActionOutcome.Unconfirmed
            VERIFIED.containsMatchIn(t) || UNCHANGED.containsMatchIn(t) -> ActionOutcome.Confirmed
            else -> null
        }
    }

    /** The same action, unconfirmed this many times (each already tried two ways), ends the run: it will not land. */
    const val MAX_SAME_UNCONFIRMED = 3

    private val OUTCOME_PREFIX = Regex("""^\s*Outcome:[^.]*\.\s*""", RegexOption.IGNORE_CASE)
    private val ELEMENT_ID = Regex("""\bn\d+\b\s*""")

    /** A short label for a step, from its result: "Tapped "Save"", "Wi-Fi: off → on requested". */
    fun label(result: ToolResult, tool: String): String {
        val body = result.text.trim().replaceFirst(OUTCOME_PREFIX, "")
        // The first clause: what was done, without how a retry went ("…, then as a touch (…)").
        val first = body.lineSequence().firstOrNull().orEmpty().substringBefore(';').substringBefore(", then ")
            .substringBefore(" had no visible effect").trim().removeSuffix(".")
        val clean = first.replace(ELEMENT_ID, "").replace(Regex("\\s+,"), ",").replace(Regex("\\s{2,}"), " ").trim()
        return (clean.ifBlank { tool }).let { if (it.length > MAX_LABEL) it.take(MAX_LABEL - 1) + "…" else it }
    }

    /** The refusal a tap or typing in ATOM's own app gets during a task. Nothing ran, so it is not a failed step. */
    const val OWN_SCREEN_NOTE = "This is ATOM's own screen. Text there is the user's next message and runs after this " +
        "task; finish the current task."

    /**
     * The refusal a tap on a hang-up button gets during a task whose request does not ask to end the call. A small
     * model tapped "End call" on the call it had just started (phone test zq, run 51143376983) and hung up on it.
     */
    const val HANG_UP_NOTE = "Not tapped: that button ends the call, and the user did not ask to end it. The call " +
        "is on, so the call is done: tell the user it is ringing, and finish."

    /** Refusals made before a tool ran: nothing happened, so they are not steps to confirm ([ActionLedger.record]). */
    val NOT_RUN: List<String> get() = listOf(OWN_SCREEN_NOTE, HANG_UP_NOTE, Recipients.CALL_ONLY)

    /** A hang-up button in a screen read: n10 Button "End call", or a view id such as #incall_end_call. */
    private val CALL_ON = Regex(
        """"(?:end call|hang ?up|end the call|disconnect)"|#[\w.]*(?:end_?call|hang_?up|incall_end)""",
        RegexOption.IGNORE_CASE,
    )

    /** Whether [text] (a screen read, or what a tool sent back) shows the in-call screen, or the hang-up refusal. */
    fun showsCallOn(text: String): Boolean = text.startsWith(HANG_UP_NOTE) || CALL_ON.containsMatchIn(text)

    /** "tap did not work (Unknown element id 'x')": a screen action that failed with an error. */
    fun errorLabel(result: ToolResult, tool: String): String {
        val why = result.text.trim().lineSequence().firstOrNull().orEmpty().substringBefore(". ").removeSuffix(".").take(60)
        return if (why.isBlank()) "$tool did not work" else "$tool did not work ($why)"
    }

    fun couldNotConfirm(open: List<ActionLedger.Step>): String =
        "Could not confirm: " + open.map { it.label }.distinct().take(3).joinToString("; ")

    private val ACKNOWLEDGED = Regex(
        """unconfirm|not (been )?(confirm|verif)|(could|can|did)( ?no|n['’])t (confirm|verify|check)|cannot (confirm|verify)|unable to (confirm|verify)|not sure (it|whether|if)""",
        RegexOption.IGNORE_CASE,
    )

    /** Whether an answer already says plainly that something could not be confirmed. */
    fun acknowledges(answer: String): Boolean = ACKNOWLEDGED.containsMatchIn(answer)

    /** The line added to an answer that claims more than the checks showed. */
    fun note(verdict: TaskVerdict): String = when (verdict.status) {
        TaskStatus.Verified -> ""
        TaskStatus.NotVerified -> if (verdict.evidence.startsWith("Could not confirm")) verdict.evidence + "." else "Not verified: ${verdict.evidence}."
        TaskStatus.Failed -> "Failed: ${verdict.evidence}."
    }

    /** Sent (internal) when the model wants to finish with steps still unconfirmed. Short, for small models. */
    fun nudge(why: String): String =
        "Before you answer, check your work. $why. Look at the screen or the state again (read_screen, or the tool " +
            "that reads it). If it did not take effect, try another way once: another element, scroll to find it, " +
            "reopen the app, or a direct tool. If you still cannot confirm it, tell the user plainly what you could " +
            "not confirm. Do not say it is done."

    /** The end-of-task check: the request, what each step reported, and the screen and state now. */
    fun finalCheck(request: String, ledger: ActionLedger, finalState: String?): String = buildString {
        append("Check the task before it is reported. Do not call any tool. Compare the request with the final state ")
        append("and reply with exactly one line: \"VERIFIED: <the fact that shows it>\", \"NOT VERIFIED: <what is missing>\" ")
        append("or \"FAILED: <what went wrong>\".\n\nRequest: ").append(request.trim().take(MAX_REQUEST))
        append("\nSteps:")
        ledger.all.takeLast(MAX_STEPS).forEach { s ->
            append("\n- ").append(s.label).append(" (")
            append(if (s.outcome == ActionOutcome.Confirmed) "confirmed" else if (s.settled) "tried again, worked" else "not confirmed")
            append(')')
        }
        if (!finalState.isNullOrBlank()) append("\nFinal screen and state:\n").append(finalState.trim().take(MAX_STATE))
    }

    private val VERDICT = Regex("""^[\s*_>#-]*(NOT VERIFIED|NOT_VERIFIED|UNVERIFIED|VERIFIED|FAILED)\b\W*(.*)$""", RegexOption.IGNORE_CASE)

    /** The first verdict line of the final check's reply, or null when it gave none. */
    fun parse(reply: String): TaskVerdict? {
        for (line in reply.lineSequence()) {
            val m = VERDICT.find(line.trim()) ?: continue
            val status = when (m.groupValues[1].uppercase().replace('_', ' ')) {
                "VERIFIED" -> TaskStatus.Verified
                "FAILED" -> TaskStatus.Failed
                else -> TaskStatus.NotVerified
            }
            val evidence = m.groupValues[2].trim().trim('"', '*', ' ').removeSuffix(".").take(MAX_EVIDENCE)
            return TaskVerdict(status, evidence.ifBlank { if (status == TaskStatus.Verified) "the final state matches the request" else "no detail given" })
        }
        return null
    }

    /**
     * The verdict the run ends with. The final check can only lower what the action checks found (a model judging
     * its own work is not proof): Verified needs both; otherwise the lower of the two, with its evidence.
     */
    fun combine(actions: TaskVerdict?, check: TaskVerdict?): TaskVerdict? {
        if (actions == null) return check?.takeIf { it.status != TaskStatus.Verified }
        if (check == null) return actions
        return when {
            actions.status == TaskStatus.Verified -> check
            actions.status == TaskStatus.Failed || check.status != TaskStatus.Failed -> actions
            else -> check
        }
    }

    private const val MAX_LABEL = 90
    private const val MAX_REQUEST = 400
    private const val MAX_STEPS = 8
    private const val MAX_STATE = 2_000
    private const val MAX_EVIDENCE = 140
}
