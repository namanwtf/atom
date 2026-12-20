package atom.device.screen

import atom.core.tool.OneTimeCodes
import atom.core.tool.ToolContext
import atom.core.tool.ToolResult
import atom.device.Accessibility
import atom.device.apps.AppRules
import atom.ui.feature.PhonePace
import kotlinx.coroutines.withTimeoutOrNull

/**
 * For a spoken request ([PhonePace.quick]): a phone action's result also carries the screen as it is after the
 * action, read the way read_screen reads it (one-time codes hidden, password fields masked), so the model goes on
 * without a separate read_screen call: one model round trip less for every step. A screen that now shows an app the
 * user keeps ATOM out of is not read.
 *
 * At any pace, an action that failed on an id the model should not have used (a guess, or one from an older read)
 * gets the screen too, with fresh ids: the model would read the screen next anyway, so this saves that round trip.
 */
internal object QuickScreen {
    /** The actions that change the screen. */
    private val ACTIONS = setOf("tap", "long_press", "type_text", "paste_text", "scroll", "swipe", "global_action", "open_app")

    const val HEADER = "The screen now (read after the action; no need to call read_screen):"
    const val RETRY = "The screen now (fresh ids; use these, no need to call read_screen):"
    const val HIDDEN = "The screen now shows an app the user keeps ATOM out of, so it was not read."

    suspend fun after(name: String, result: ToolResult, ctx: ToolContext): ToolResult {
        if (name !in ACTIONS) return result
        val retry = result.isError && staleId(result.text)
        if (!retry && (!PhonePace.quick || result.isError)) return result
        val svc = Accessibility.service ?: return result
        if (!ScreenGate.usable(svc)) return result
        if (AppRules.hiddenOnScreen(svc) != null) return result.copy(text = result.text + "\n\n" + HIDDEN)
        val screen = withTimeoutOrNull(READ_MS) {
            runCatching { OneTimeCodes.hide(UiController.read(svc, ctx.limits.screenTreeChars)) }.getOrNull()
        } ?: return result
        return result.copy(text = result.text + "\n\n" + (if (retry) RETRY else HEADER) + "\n" + screen)
    }

    /** An error that says the element id was not one from the latest read. */
    internal fun staleId(error: String): Boolean = STALE.containsMatchIn(error)

    private val STALE = Regex("""Unknown element id|read_screen again""")

    private const val READ_MS = 3_000L
}
