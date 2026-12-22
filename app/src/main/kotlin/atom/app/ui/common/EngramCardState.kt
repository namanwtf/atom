package atom.app.ui.common

import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import atom.app.R
import atom.app.link.EngramConnect

/** The "Connect to Engram" card as a screen draws it: what it says and its one button. */
internal class EngramCardUi(
    val card: EngramConnect.Card,
    @StringRes val text: Int,
    @StringRes val button: Int?,
    val onButton: () -> Unit,
)

/**
 * The card's state for a screen: rechecked whenever the screen comes back (Engram installed or removed, unlocked, turned
 * on), and the one button wired to [EngramConnect]. Null when there is nothing to show.
 */
@Composable
internal fun rememberEngramCard(setup: Boolean): EngramCardUi? {
    val context = LocalContext.current
    val state by EngramConnect.state.collectAsStateWithLifecycle()
    var installed by remember { mutableStateOf(EngramConnect.installed(context)) }
    var connected by remember { mutableStateOf(EngramConnect.connected(context)) }
    var declined by remember { mutableStateOf(EngramConnect.declined(context)) }
    LifecycleResumeEffect(state) {
        installed = EngramConnect.installed(context)
        connected = EngramConnect.connected(context)
        declined = EngramConnect.declined(context)
        onPauseOrDispose { }
    }
    val card = EngramConnect.card(installed, connected, declined, state, setup) ?: return null
    val text = when (card) {
        EngramConnect.Card.Offer -> if (setup) R.string.engram_connect_text else R.string.engram_connect_home
        EngramConnect.Card.Working -> R.string.engram_connect_working
        EngramConnect.Card.Done -> R.string.engram_connected_text
        is EngramConnect.Card.Trouble -> when (card.problem) {
            EngramConnect.Problem.Locked -> R.string.engram_problem_locked
            EngramConnect.Problem.TurnedOff -> R.string.engram_problem_off
            EngramConnect.Problem.NotAllowed -> R.string.engram_problem_not_allowed
            EngramConnect.Problem.NoAnswer -> R.string.engram_problem_no_answer
        }
    }
    val button = when (card.action) {
        EngramConnect.Action.Connect -> R.string.engram_connect_button
        EngramConnect.Action.OpenEngram -> R.string.engram_open
        null -> null
    }
    return EngramCardUi(card, text, button) {
        when (card.action) {
            EngramConnect.Action.Connect -> EngramConnect.start(context)
            EngramConnect.Action.OpenEngram -> EngramConnect.openEngram(context)
            null -> Unit
        }
    }
}
