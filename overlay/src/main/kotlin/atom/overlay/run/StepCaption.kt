package atom.overlay.run

import atom.ui.feature.HostStep
import atom.ui.feature.StepState

/**
 * The pointer's one-line caption: the step before and the one under way, in plain words ("Opening Clock → tapping
 * 7:00"). Built from the run's steps (tool name and its one-line arguments) and the label of the element the pointer
 * is on. Pure, so it is unit-tested.
 */
internal object StepCaption {
    private val ARG = Regex("""(\w+)=("([^"]*)"|[^,]+)""")

    /** `app="Clock", hour=7` → {app: Clock, hour: 7}. */
    fun args(summary: String): Map<String, String> =
        ARG.findAll(summary).associate { m -> m.groupValues[1] to (m.groupValues[3].ifEmpty { m.groupValues[2] }).trim().trimEnd('…', '"') }

    /** One step in words, starting with a capital; [label] is the tapped element's text, when known. */
    fun phrase(tool: String, summary: String, label: String? = null): String {
        val a = args(summary)
        fun q(s: String?, max: Int = 24) = s?.takeIf { it.isNotBlank() }?.let { if (it.length > max) it.take(max - 1) + "…" else it }
        return when (tool) {
            "open_app", "launch_app", "background_open_app" -> q(a["app"] ?: a["package"])?.let { "Opening $it" } ?: "Opening an app"
            "tap" -> q(label)?.let { "Tapping $it" } ?: "Tapping"
            "long_press" -> q(label)?.let { "Holding $it" } ?: "Holding"
            "type_text", "paste_text" -> q(a["text"], 20)?.let { "Typing “$it”" } ?: "Typing"
            "scroll" -> "Scrolling ${a["direction"] ?: ""}".trim()
            "swipe" -> "Swiping"
            "read_screen" -> "Reading the screen"
            "guide_step" -> q(a["say"], 28) ?: "Showing you where to tap"
            "global_action" -> when (a["action"]) {
                "back" -> "Going back"
                "home" -> "Going home"
                "recents" -> "Opening recent apps"
                "notifications" -> "Opening notifications"
                "quick_settings" -> "Opening quick settings"
                else -> "Pressing ${a["action"] ?: "a key"}"
            }
            "set_alarm" -> {
                val h = a["hour"]?.toIntOrNull()
                val m = a["minute"]?.toIntOrNull() ?: 0
                if (h != null) "Setting %d:%02d".format(h, m) else "Setting an alarm"
            }
            "open_url" -> "Opening a link"
            "send_message" -> q(a["to"])?.let { "Texting $it" } ?: "Sending a message"
            "send_file" -> q(a["to"])?.let { "Sending a file to $it" } ?: "Sending a file"
            "play_music" -> q(a["query"])?.let { "Playing $it" } ?: "Playing music"
            "navigate" -> q(a["to"])?.let { "Directions to $it" } ?: "Starting directions"
            "add_contact" -> q(a["name"])?.let { "Adding $it to contacts" } ?: "Adding a contact"
            "compose_email" -> q(a["to"])?.let { "Writing an email to $it" } ?: "Writing an email"
            "share_to_app" -> q(a["app"])?.let { "Sharing to $it" } ?: "Sharing"
            "reply_to_notification" -> q(a["from"])?.let { "Replying to $it" } ?: "Replying"
            "phone_call" -> {
                val how = when {
                    a["video"] == "true" -> " (video)"
                    a["app"]?.contains("whatsapp", ignoreCase = true) == true -> " on WhatsApp"
                    else -> ""
                }
                q(a["to"])?.let { "Calling $it$how" } ?: "Making a call$how"
            }
            "take_photo" -> "Opening the camera"
            else -> tool.replace('_', ' ').replaceFirstChar { it.uppercase() }
        }
    }

    /**
     * The caption for the step under way: the step before it, an arrow, then this one ("Opening Clock → tapping
     * 7:00"); just this one when it is the first. Reads of the screen in between are left out.
     */
    fun of(steps: List<HostStep>, label: String?): String {
        val current = steps.lastOrNull { it.state == StepState.Running } ?: steps.lastOrNull() ?: return ""
        val now = phrase(current.tool, current.summary, label)
        val before = steps.takeWhile { it !== current }.lastOrNull { it.tool != "read_screen" && it.state != StepState.Failed }
            ?: return now
        return phrase(before.tool, before.summary) + " → " + now.replaceFirstChar { it.lowercase() }
    }
}
