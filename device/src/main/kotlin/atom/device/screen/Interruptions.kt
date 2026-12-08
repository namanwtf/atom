package atom.device.screen

/**
 * Pop-ups that get in the way of a task: a "Rate this app" or "Update available" prompt, an offer, a "Turn on
 * notifications?" nag, or Android asking for a permission. read_screen adds one line naming the pop-up and the button
 * that closes it, so the model clears it and carries on instead of treating the pop-up as the task. ATOM never closes
 * anything by itself here: a pop-up can be part of the task. Pure, so it is unit-tested.
 */
internal object Interruptions {
    private val permissionApps = setOf("com.android.permissioncontroller", "com.google.android.permissioncontroller")

    private val trigger = Regex(
        """\b(rate (this|the|our) app|rate us|how would you rate|enjoying|leave a review|write a review|update available|""" +
            """new version|update now|turn on notifications|allow notifications|get notified|special offer|limited time|""" +
            """upgrade to premium|try premium|go premium|free trial|what s new|whats new|save password|save your password)\b""",
    )

    private val dismiss = setOf(
        "not now", "no thanks", "no thank you", "maybe later", "later", "remind me later", "ask me later", "skip",
        "close", "dismiss", "not interested", "never", "no", "cancel", "x",
    )

    /** The line read_screen adds for [labels] (element id to its label) of [app], or null when nothing is in the way. */
    fun hint(app: String?, labels: Map<String, String>): String? {
        if (app in permissionApps) {
            return "Note: Android is asking for a permission. Allow it only if the task needs it; otherwise choose " +
                "\"Don't allow\"."
        }
        val shown = labels.mapValues { (_, label) -> norm(label) }.filterValues { it.isNotEmpty() && it.length <= MAX_LABEL }
        val cause = shown.entries.firstOrNull { trigger.containsMatchIn(it.value) } ?: return null
        val close = shown.entries.firstOrNull { it.value in dismiss } ?: return null
        val what = labels.getValue(cause.key).trim().take(60)
        val button = labels.getValue(close.key).trim().ifEmpty { "close" }
        return "Note: a pop-up is in the way (\"$what\"). If it is not part of the task, close it with ${close.key} " +
            "\"$button\" and carry on with the task."
    }

    private fun norm(s: String): String = s.lowercase().replace(Regex("""[^\p{L}\p{N}]+"""), " ").trim()

    /** Longer labels are paragraphs, not a pop-up's title or button. */
    private const val MAX_LABEL = 80
}
