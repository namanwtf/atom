package atom.overlay.live

import android.content.Context
import android.view.Gravity
import android.view.WindowManager
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import atom.overlay.OverlayRuntime
import atom.overlay.window.OverlayWindow
import atom.overlay.window.Windows
import atom.ui.components.PalMood
import atom.ui.components.PixelLumen
import atom.voice.R
import atom.voice.live.Live
import atom.voice.live.LiveState
import atom.voice.live.palMood
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/**
 * The pixel Lumen over whatever app is open while a Live session runs. It listens (glowing brighter as the user
 * speaks), talks with a caption of what it says, works, and shows "done" or "needs you" before it leaves.
 * Tap: mute or unmute the microphone. Hold: end Live. Drag: move it; it snaps to the nearest side and stays there
 * next time.
 */
internal object LivePal {
    private var window: OverlayWindow? = null
    private val mood = mutableStateOf(PalMood.Listening)
    private val level = mutableFloatStateOf(0f)
    private val caption = mutableStateOf("")
    private val onRight = mutableStateOf(true)
    private var leaving: Job? = null
    private var captionClear: Job? = null
    private var started = false

    fun start() {
        if (started) return
        started = true
        OverlayRuntime.scope.launch { Live.state.collect { onState(it) } }
    }

    private fun onState(s: LiveState) {
        val m = palMood(s) ?: return remove()
        leaving?.cancel()
        leaving = null
        mood.value = m
        if (s is LiveState.Ended) {
            if (window == null) return // a session that never showed does not pop up to say bye
            level.floatValue = 0f
            caption.value = ""
            leaving = OverlayRuntime.scope.launch {
                delay(if (m == PalMood.NeedsYou) NEEDS_YOU_MS else DONE_MS)
                remove()
            }
            return
        }
        if (s is LiveState.On) {
            level.floatValue = s.level
            when {
                s.muted -> showCaption(OverlayRuntime.app.getString(R.string.live_muted))
                s.speaking && s.said.isNotBlank() -> showCaption(s.said.trim().takeLast(CAPTION_CHARS))
                // ATOM stopped talking: the caption stays a moment, then goes (scheduled once).
                caption.value.isNotEmpty() && captionClear == null -> captionClear = OverlayRuntime.scope.launch {
                    delay(CAPTION_LINGER_MS)
                    caption.value = ""
                    captionClear = null
                }
            }
        }
        show()
    }

    private fun showCaption(text: String) {
        captionClear?.cancel()
        captionClear = null
        caption.value = text
    }

    private fun show() {
        if (window?.attached == true) return
        val slot = Windows.runOverlay() ?: return
        val prefs = prefs(slot.context)
        onRight.value = prefs.getBoolean(K_RIGHT, true)
        val dm = slot.context.resources.displayMetrics
        val params = OverlayWindow.params(
            slot.type,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
        ).apply {
            gravity = Gravity.TOP or if (onRight.value) Gravity.END else Gravity.START
            x = (MARGIN_DP * dm.density).roundToInt()
            y = (prefs.getFloat(K_Y, DEFAULT_Y) * dm.heightPixels).roundToInt()
        }
        lateinit var w: OverlayWindow
        w = OverlayWindow(slot.context, params) { Pal(onDrag = { dx, dy -> drag(w, dx, dy) }, onDragEnd = { snap(w) }) }
        if (w.show()) window = w
    }

    private fun drag(w: OverlayWindow, dx: Float, dy: Float) {
        val p = w.params
        val dm = w.view.resources.displayMetrics
        p.x = (p.x + if (onRight.value) -dx else dx).roundToInt().coerceIn(0, (dm.widthPixels - w.view.width).coerceAtLeast(0))
        p.y = (p.y + dy).roundToInt().coerceIn(0, (dm.heightPixels - w.view.height).coerceAtLeast(0))
        w.update()
    }

    /** To the nearest side, where it stays for the next session too. */
    private fun snap(w: OverlayWindow) {
        val p = w.params
        val dm = w.view.resources.displayMetrics
        val palSide = (SIZE_DP * dm.density).roundToInt()
        val centre = if (onRight.value) dm.widthPixels - p.x - palSide / 2 else p.x + palSide / 2
        val right = centre > dm.widthPixels / 2
        onRight.value = right
        p.gravity = Gravity.TOP or if (right) Gravity.END else Gravity.START
        p.x = (MARGIN_DP * dm.density).roundToInt()
        w.update()
        prefs(w.view.context).edit().putBoolean(K_RIGHT, right).putFloat(K_Y, p.y.toFloat() / dm.heightPixels.coerceAtLeast(1)).apply()
    }

    private fun remove() {
        leaving?.cancel()
        leaving = null
        captionClear?.cancel()
        captionClear = null
        caption.value = ""
        window?.remove()
        window = null
    }

    @Composable
    private fun Pal(onDrag: (Float, Float) -> Unit, onDragEnd: () -> Unit) {
        val hint = stringResource(R.string.live_pal_hint)
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (onRight.value) Caption()
            Box(
                Modifier
                    .size(SIZE_DP.dp)
                    .pointerInput(Unit) { detectTapGestures(onTap = { Live.toggleMute() }, onLongPress = { Live.stop() }) }
                    .pointerInput(Unit) {
                        detectDragGestures(onDragEnd = onDragEnd, onDragCancel = onDragEnd) { change, amount ->
                            change.consume()
                            onDrag(amount.x, amount.y)
                        }
                    },
            ) {
                PixelLumen(mood.value, Modifier.fillMaxSize(), level = level.floatValue, description = hint)
            }
            if (!onRight.value) Caption()
        }
    }

    @Composable
    private fun Caption() {
        val text = caption.value
        if (text.isEmpty()) return
        Text(
            text,
            color = Color(0xFFFFF6DC),
            fontSize = 13.sp,
            lineHeight = 17.sp,
            maxLines = 3,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier
                .widthIn(max = 220.dp)
                .background(Color(0xE61C1824), RoundedCornerShape(14.dp))
                .padding(horizontal = 12.dp, vertical = 8.dp),
        )
    }

    private fun prefs(context: Context) = context.applicationContext.getSharedPreferences("atom4_live_pal", Context.MODE_PRIVATE)

    private const val SIZE_DP = 64
    private const val MARGIN_DP = 8
    private const val DEFAULT_Y = 0.12f
    private const val DONE_MS = 2_500L
    private const val NEEDS_YOU_MS = 6_000L
    private const val CAPTION_LINGER_MS = 2_500L
    private const val CAPTION_CHARS = 140
    private const val K_RIGHT = "right"
    private const val K_Y = "y"
}
