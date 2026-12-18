package atom.overlay.live

import android.view.Gravity
import android.view.WindowManager
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import atom.overlay.OverlayRuntime
import atom.overlay.window.OverlayWindow
import atom.overlay.window.Windows
import atom.ui.components.PalMood
import atom.ui.components.PixelLumen
import atom.voice.live.Live
import atom.voice.live.LiveState
import atom.voice.live.palMood
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * The pixel Lumen in the top corner while a Live session runs, over whatever app is open: listening, talking,
 * working, then a short "done" (or "needs you" when it could not go on) before it leaves. Touches pass through it,
 * so it never gets in the way of a tap.
 */
internal object LivePal {
    private var window: OverlayWindow? = null
    private val mood = mutableStateOf(PalMood.Listening)
    private var leaving: Job? = null
    private var started = false

    fun start() {
        if (started) return
        started = true
        OverlayRuntime.scope.launch { Live.state.collect { onState(it) } }
    }

    private fun onState(s: LiveState) {
        val m = palMood(s)
        if (m == null) return remove()
        leaving?.cancel()
        leaving = null
        if (s is LiveState.Ended) {
            if (window == null) return // nothing on screen: a session that never showed does not pop up to say bye
            mood.value = m
            leaving = OverlayRuntime.scope.launch {
                delay(if (m == PalMood.NeedsYou) NEEDS_YOU_MS else DONE_MS)
                remove()
            }
            return
        }
        mood.value = m
        show()
    }

    private fun show() {
        if (window?.attached == true) return
        val slot = Windows.runOverlay() ?: return
        val side = (SIZE_DP * slot.context.resources.displayMetrics.density).toInt()
        val params = OverlayWindow.params(slot.type, side, side, OverlayWindow.PASS_THROUGH).apply {
            gravity = Gravity.TOP or Gravity.END
            x = (MARGIN_DP * slot.context.resources.displayMetrics.density).toInt()
            y = (TOP_DP * slot.context.resources.displayMetrics.density).toInt()
            if (slot.type == WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY) alpha = OverlayWindow.MAX_PASS_THROUGH_ALPHA
        }
        val w = OverlayWindow(slot.context, params) { PixelLumen(mood.value, Modifier.fillMaxSize()) }
        if (w.show()) window = w
    }

    private fun remove() {
        leaving?.cancel()
        leaving = null
        window?.remove()
        window = null
    }

    private const val SIZE_DP = 64
    private const val MARGIN_DP = 8
    private const val TOP_DP = 96
    private const val DONE_MS = 2_500L
    private const val NEEDS_YOU_MS = 6_000L
}
