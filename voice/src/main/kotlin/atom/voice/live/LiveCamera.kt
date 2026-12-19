package atom.voice.live

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Live's camera view: while the user has it open on the Live screen, the real-time model sees the back camera's
 * picture instead of the phone's screen. Phone actions still work on the screen. Frames exist only in memory and
 * only while the view is open; closing it or ending the session goes back to the screen, and so does a camera that
 * stops sending pictures (the user left ATOM for another app, or another app took the camera).
 */
object LiveCamera {
    private val _on = MutableStateFlow(false)
    val on: StateFlow<Boolean> = _on.asStateFlow()

    @Volatile
    private var latest: ByteArray? = null

    @Volatile
    private var latestAt = 0L

    @Volatile
    private var shownAt = 0L

    fun show(on: Boolean, now: Long = System.currentTimeMillis()) {
        latest = null
        shownAt = now
        _on.value = on
    }

    /** A new camera picture (JPEG), from the view while it is open. */
    fun offer(jpeg: ByteArray, now: Long = System.currentTimeMillis()) {
        if (!_on.value) return
        latest = jpeg
        latestAt = now
    }

    /**
     * What to send instead of the screen: the newest camera picture, [LiveFrame.Same] while the camera is starting,
     * or null when the screen is sent: the view is closed, or the camera stopped sending pictures (the user went to
     * another app, the camera failed). Pictures coming in again switch back to the camera.
     */
    fun frame(now: Long = System.currentTimeMillis()): LiveFrame? {
        if (!_on.value) return null
        val jpeg = latest ?: return if (now - shownAt <= START_MS) LiveFrame.Same else null
        return if (now - latestAt > STALE_MS) null else LiveFrame.Image(jpeg)
    }

    /**
     * For Live with the user's own model: the camera picture to send with what the user just said, while the view
     * is open. The model sees it as a picture from outside (it never counts as the user's words).
     */
    fun turnContext(now: Long = System.currentTimeMillis()): atom.ui.feature.TurnContext? {
        val image = (frame(now) as? LiveFrame.Image)?.jpeg ?: return null
        return atom.ui.feature.TurnContext(
            text = "The user is showing you this through the phone's back camera (not the screen). Answer about what it shows.",
            imageJpeg = image,
            note = "(camera picture)",
            source = "the phone's camera",
        )
    }

    private const val STALE_MS = 3_000L
    private const val START_MS = 5_000L
}
