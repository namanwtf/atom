package atom.app.ui.report

/**
 * Routes of the Report a problem screen:
 *  - "report": from the drawer, Settings or About, with no conversation;
 *  - "report/<conversationId>": about the last run of that conversation (the drawer while a chat is open, a failed
 *    task's notification);
 *  - "report/screen/<conversationId>": the same, from the chat's action under a failed run, which captured the
 *    screen just before. Only this route offers that capture, so an older capture never rides along.
 */
object ReportRoutes {
    const val REPORT = "report"
    private const val SCREEN = "screen/"

    fun matches(route: String) = route == REPORT || route.startsWith("$REPORT/")

    fun conversationOf(route: String): String? =
        route.removePrefix(REPORT).removePrefix("/").removePrefix(SCREEN).takeIf { it.isNotBlank() }

    /** True when the screen was captured for this report (see [forConversation]). */
    fun screenCaptured(route: String): Boolean = route.startsWith("$REPORT/$SCREEN") && conversationOf(route) != null

    fun forConversation(id: String?, screenCaptured: Boolean = false) = when {
        id.isNullOrBlank() -> REPORT
        screenCaptured -> "$REPORT/$SCREEN$id"
        else -> "$REPORT/$id"
    }
}
