package atom.device.screen

import atom.core.tool.optBoolean
import atom.core.tool.optInt
import atom.core.tool.optString
import atom.device.messaging.SendButton
import kotlinx.serialization.json.JsonObject

/**
 * Whether a screen step would send something: a tap on a Send button, or typing with the keyboard's Send/Enter key
 * pressed after. Used where every send must be asked about first (a task another app of the suite started), so the
 * model cannot send by tapping the button itself instead of using the message tools.
 */
object SendTaps {
    /** True when [tool] with [args] taps an element labelled Send, or types and presses Enter. */
    fun sends(tool: String, args: JsonObject): Boolean = when (tool) {
        "tap" -> labels(args).any { SendButton.saysSend(it) }
        "type_text" -> args.optBoolean("submit") == true
        "press_key" -> args.optString("key")?.lowercase()?.let { it == "enter" || it == "send" } == true
        else -> false
    }

    private fun labels(args: JsonObject): List<String> {
        val id = args.optString("id")?.takeIf { it.isNotBlank() }
        val area = args.optString("area")?.takeIf { id == null && it.isNotBlank() }?.let(TapArea::parse)
        val x = args.optInt("x")
        val y = args.optInt("y")
        return when {
            id != null -> listOfNotNull(UiController.labelOf(id) ?: TapTargets.labelOf(id))
            area != null -> TapTargets.labelsIn(area)
            x != null && y != null -> TapTargets.labelsAt(x, y)
            else -> emptyList()
        }
    }
}
