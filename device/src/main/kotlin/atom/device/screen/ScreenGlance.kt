package atom.device.screen

import atom.device.Accessibility
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope

/**
 * One look at the app in front when the user says "Hey ATOM", through Atom's accessibility service: its outline
 * (read_screen's walk) and one small screenshot. Taken once per wake word, on request only; nothing is kept here.
 */
object ScreenGlance {
    /**
     * [secure]: the window is protected (FLAG_SECURE), so nothing of it may be used. [passwordShown]: a password field
     * is on screen. [screenshotJpeg] is null when the frame could not be taken (or is protected).
     */
    class Glance(
        val packageName: String?,
        val text: String,
        val passwordShown: Boolean,
        val secure: Boolean,
        val screenshotJpeg: ByteArray?,
    )

    private const val MAX_SIDE = 1024
    private const val QUALITY = 70

    /** Null when the service is not connected or the screen is off or locked. */
    suspend fun take(maxChars: Int = 6_000): Glance? {
        val svc = Accessibility.service ?: return null
        if (!ScreenGate.usable(svc)) return null
        // An app the user keeps ATOM out of: nothing of the screen is read, like a protected window.
        val blocked = Glance(null, "", passwordShown = false, secure = true, screenshotJpeg = null)
        if (atom.device.apps.AppRules.hiddenOnScreen(svc) != null) return blocked
        val glance = coroutineScope {
            // The frame is asked for first: it is the moment the user spoke, before anything of Atom is drawn.
            val shot = async { runCatching { Screenshots.glimpse(svc, MAX_SIDE, QUALITY) }.getOrNull() }
            val text = runCatching { UiController.glance(svc, maxChars) }.getOrNull()
            val frame = shot.await()
            Glance(
                packageName = text?.packageName,
                text = text?.text.orEmpty(),
                passwordShown = text?.passwordShown == true,
                secure = frame?.secure == true,
                screenshotJpeg = frame?.jpeg,
            )
        }
        // Checked again after: the app may have come to the front while the screen was read.
        return if (atom.device.apps.AppRules.hiddenOnScreen(svc) != null) blocked else glance
    }
}

/**
 * One frame for Live mode, about once a second while a session runs: [jpeg] is null when this frame could not be
 * taken (screenshots are rate-limited) or, with [secure], when the app in front protects its window.
 */
class LiveFrameShot(val jpeg: ByteArray?, val secure: Boolean)

object LiveFrames {
    /** Null when ATOM's phone control is off or the screen is off or locked. */
    suspend fun frame(maxSide: Int, quality: Int = 60): LiveFrameShot? {
        val svc = Accessibility.service ?: return null
        if (!ScreenGate.usable(svc)) return null
        // An app the user keeps ATOM out of is shown like a secure screen: nothing of it reaches the model. Checked
        // before and after the shot, over every app window on screen.
        if (atom.device.apps.AppRules.hiddenOnScreen(svc) != null) return LiveFrameShot(null, secure = true)
        val g = runCatching { Screenshots.glimpse(svc, maxSide, quality) }.getOrNull() ?: return LiveFrameShot(null, secure = false)
        if (atom.device.apps.AppRules.hiddenOnScreen(svc) != null) return LiveFrameShot(null, secure = true)
        return LiveFrameShot(g.jpeg, g.secure)
    }
}

/**
 * The screen at the end of a run that drove the phone, for the task-level check ([atom.core.agent.RunControl.finalState]):
 * the app in front and its outline, read once on request. Null when it cannot be read; with a password field on
 * screen only the app is named.
 */
object FinalScreen {
    suspend fun describe(maxChars: Int = 1_800): String? {
        val svc = Accessibility.service ?: return null
        if (!ScreenGate.usable(svc)) return null
        if (atom.device.apps.AppRules.hiddenOnScreen(svc) != null) return "app in front: an app the user keeps ATOM out of (not read)"
        val g = runCatching { UiController.glance(svc, maxChars) }.getOrNull() ?: return null
        val app = "app in front: ${g.packageName ?: "unknown"}"
        return if (g.passwordShown) "$app (a password field is on screen, so its content is not read)" else "$app\n${g.text}"
    }
}
