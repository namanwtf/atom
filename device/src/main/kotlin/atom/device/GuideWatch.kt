package atom.device

import android.graphics.Rect
import android.view.accessibility.AccessibilityEvent
import atom.core.guide.GuideBox
import atom.core.guide.GuideEvent
import atom.device.screen.release

/**
 * Show-me mode's view of what the user does: while a step waits ([start]), the accessibility service also subscribes
 * to taps, scrolls and new windows and hands each over, turned into a [GuideEvent]. Nothing is kept. Only other apps'
 * events count: ATOM's own overlay and chat never finish a step.
 */
object GuideWatch {
    @Volatile
    private var listener: ((GuideEvent) -> Unit)? = null

    internal val watching: Boolean get() = listener != null

    /** The events a waiting step needs on top of the task's own. */
    internal const val EVENTS = AccessibilityEvent.TYPE_VIEW_CLICKED or AccessibilityEvent.TYPE_VIEW_SCROLLED or
        AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED

    fun start(onEvent: (GuideEvent) -> Unit) {
        listener = onEvent
        Accessibility.refreshEventMask()
    }

    fun stop() {
        listener = null
        Accessibility.refreshEventMask()
    }

    /** Called by the service for each event of another app. */
    internal fun deliver(event: AccessibilityEvent) {
        val l = listener ?: return
        val pkg = event.packageName?.toString()
        val e = when (event.eventType) {
            AccessibilityEvent.TYPE_VIEW_CLICKED -> {
                val box = runCatching {
                    event.source?.let { n ->
                        try {
                            val r = Rect()
                            n.getBoundsInScreen(r)
                            GuideBox(r.left, r.top, r.right, r.bottom)
                        } finally {
                            n.release()
                        }
                    }
                }.getOrNull()
                val text = (event.text?.joinToString(" ")?.takeIf { it.isNotBlank() } ?: event.contentDescription?.toString())
                GuideEvent.Click(box, text?.trim(), pkg)
            }
            AccessibilityEvent.TYPE_VIEW_SCROLLED -> GuideEvent.Scrolled(pkg)
            AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED ->
                GuideEvent.Window(pkg, event.text?.joinToString(" ")?.trim()?.takeIf { it.isNotEmpty() })
            else -> null
        } ?: return
        runCatching { l(e) }
    }
}
