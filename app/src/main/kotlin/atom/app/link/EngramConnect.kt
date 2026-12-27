package atom.app.link

import android.content.Context
import android.content.Intent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * Connecting ATOM and Engram in one tap. With Engram installed and not connected yet, ATOM shows one card ("Connect to
 * Engram"); its one button does everything ATOM can do:
 *
 * 1. It records the person's decision that Engram may use ATOM's AI, so Engram's first request needs no second
 *    question in ATOM. Only the real Engram (its pinned signing key) can be connected this way.
 * 2. It asks Engram for one harmless read. ATOM's release build is on Engram's own allowlist, so the read simply works
 *    and Engram shows nothing. A build Engram does not know gets Engram's own approval screen: what ATOM may read, then
 *    what it may save. Engram's approval is never skipped or answered by ATOM.
 * 3. It shows one plain outcome: connected, or what went wrong with one button that fixes it.
 *
 * The decisions are pure ([card], [outcome], [connect] with its steps passed in) so they are unit-tested.
 */
internal object EngramConnect {
    /** What went wrong, each with the one thing the person can do about it. */
    enum class Problem(val fix: Fix) {
        /** Engram's memory is locked; it opens with the phone's lock in Engram. */
        Locked(Fix.OpenEngram),

        /** The person turned ATOM off in Engram (or said "Don't allow" earlier); only Engram can turn it on again. */
        TurnedOff(Fix.OpenEngram),

        /** Engram's approval was not given: "Not now", or nobody answered. Connect asks again. */
        NotAllowed(Fix.TryAgain),

        /** Engram did not answer (not running, busy, or an Engram too old for this). */
        NoAnswer(Fix.TryAgain),
    }

    enum class Fix { OpenEngram, TryAgain }

    /** Where connecting stands. */
    sealed interface State {
        data object Idle : State
        data object Working : State
        data object Connected : State
        data class Failed(val problem: Problem) : State
    }

    /** What the card shows: nothing, the offer, a progress line, the outcome. [action] is the one button, if any. */
    sealed interface Card {
        val action: Action?

        data object Offer : Card { override val action = Action.Connect }
        data object Working : Card { override val action: Action? = null }
        data object Done : Card { override val action: Action? = null }
        data class Trouble(val problem: Problem) : Card {
            override val action = when (problem.fix) {
                Fix.OpenEngram -> Action.OpenEngram
                Fix.TryAgain -> Action.Connect
            }
        }
    }

    enum class Action { Connect, OpenEngram }

    /**
     * The card for the home screen and for "Make ATOM do more" ([setup]). None without the real Engram. The home shows
     * it only until Engram is connected, and not to someone who said no to Engram in ATOM (they find it in setup); the
     * setup screen always has it, with a "Connected" line once it is.
     */
    fun card(installed: Boolean, connected: Boolean, declined: Boolean, state: State, setup: Boolean): Card? = when {
        !installed -> null
        state is State.Working -> Card.Working
        state is State.Failed -> Card.Trouble(state.problem)
        connected || state is State.Connected -> if (setup) Card.Done else null
        declined && !setup -> null
        else -> Card.Offer
    }

    /** The data classes ATOM asks Engram for when Engram does not know it: reading (general and personal) and saving. */
    const val READ = "memory.read.personal"
    const val WRITE = "memory.write"

    /** The steps of connecting, passed in so the order and the number of questions are unit-tested. */
    interface Steps {
        /** Records in ATOM that Engram may use ATOM's AI. */
        fun allowInAtom()

        /** One read that changes nothing, without any screen. */
        suspend fun probe(): EngramMemory.Reply

        /** Engram's own approval screen for [dataClass]; true when the person allowed it. */
        suspend fun approve(action: String, dataClass: String): Boolean
    }

    /** One tap's work: the person's decision in ATOM, then Engram's answer, asking Engram's approval only if Engram needs it. */
    suspend fun connect(steps: Steps): State {
        steps.allowInAtom()
        val first = steps.probe()
        val failed = first as? EngramMemory.Reply.Failed ?: return State.Connected
        if (failed.code != APPROVAL_REQUIRED || failed.approveAction == null) return outcome(failed)
        if (!steps.approve(failed.approveAction, READ)) return State.Failed(Problem.NotAllowed)
        // Saving is its own approval in Engram; reading still works when the person allows only that.
        steps.approve(failed.approveAction, WRITE)
        return outcome(steps.probe())
    }

    /** What one answer from Engram means for the card. */
    fun outcome(reply: EngramMemory.Reply): State = when (reply) {
        is EngramMemory.Reply.Ok -> State.Connected
        is EngramMemory.Reply.Failed -> State.Failed(
            when (reply.code) {
                LOCKED -> Problem.Locked
                NOT_ALLOWED, USER_DISABLED -> Problem.TurnedOff
                APPROVAL_REQUIRED -> Problem.NotAllowed
                else -> Problem.NoAnswer
            },
        )
    }

    private const val LOCKED = -32001
    private const val NOT_ALLOWED = -32002
    private const val APPROVAL_REQUIRED = -32003
    private const val USER_DISABLED = -32013

    private const val APPROVAL_MS = 120_000L
    private const val CONNECTED_KEY = "engram_connected"

    private val current = MutableStateFlow<State>(State.Idle)

    /** Where connecting stands now, shared by every screen that shows the card. */
    val state: StateFlow<State> = current.asStateFlow()

    /** True when the real Engram is on this phone. */
    fun installed(context: Context): Boolean = EngramClient.find(context) != null

    /**
     * True once this phone's Engram was connected: by the card, or earlier by allowing Engram when it first asked ATOM.
     * Tied to Engram's signing key, so another app with Engram's name is never "connected".
     */
    fun connected(context: Context): Boolean {
        val engram = EngramMemory.pkg(context)
        val cert = LinkCallers.certificate(context.packageManager, engram) ?: return false
        if (LinkCallers.pins(context)[engram]?.contains(cert) != true) return false
        val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        return prefs.getString(CONNECTED_KEY, null) == cert ||
            LinkCallers.decided(context).any { (key, allowed) -> allowed && key == "$engram:$cert" }
    }

    /** True when the person refused Engram in ATOM, or turned it off later under "Apps that use ATOM's AI". */
    fun declined(context: Context): Boolean =
        LinkCallers.decided(context).any { (key, allowed) -> !allowed && key.startsWith(EngramMemory.pkg(context) + ":") }

    /** Connecting outlives the screen that started it: Engram's approval screen can take a while. */
    private val scope by lazy { CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate) }

    /** The one button: starts connecting, unless it is already under way. */
    fun start(context: Context) {
        if (current.value is State.Working) return
        val app = context.applicationContext
        scope.launch { connect(app) }
    }

    /** The one button's work, on this phone. */
    private suspend fun connect(context: Context) {
        if (current.value is State.Working) return
        val app = context.applicationContext
        val engram = EngramMemory.pkg(app)
        val cert = LinkCallers.certificate(app.packageManager, engram)
        if (EngramClient.find(app) == null || cert == null) {
            current.value = State.Failed(Problem.NoAnswer)
            return
        }
        current.value = State.Working
        val result = runCatching {
            connect(object : Steps {
                override fun allowInAtom() = LinkCallers.decide(app, engram, cert, allowed = true)
                override suspend fun probe() = EngramClient.askQuietly(app) { id -> EngramMemory.search(id, "ATOM", 1, null, emptyList(), null) }
                override suspend fun approve(action: String, dataClass: String) = EngramApproveActivity.ask(app, action, dataClass, APPROVAL_MS)
            })
        }.getOrElse { State.Failed(Problem.NoAnswer) }
        if (result is State.Connected) {
            app.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(CONNECTED_KEY, cert).apply()
        }
        current.value = result
    }

    /** Opens Engram itself, to unlock it or to turn ATOM on again under its Privacy screen. */
    fun openEngram(context: Context) {
        val launch = context.packageManager.getLaunchIntentForPackage(EngramMemory.pkg(context)) ?: return
        runCatching { context.startActivity(launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
        // Coming back, the person taps Connect again; the trouble line stays until then.
    }

    private const val PREFS = "atom4_link"
}
