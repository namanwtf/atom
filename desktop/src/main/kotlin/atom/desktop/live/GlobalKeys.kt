package atom.desktop.live

import com.github.kwhat.jnativehook.GlobalScreen
import com.github.kwhat.jnativehook.NativeInputEvent
import com.github.kwhat.jnativehook.keyboard.NativeKeyEvent
import com.github.kwhat.jnativehook.keyboard.NativeKeyListener
import com.github.kwhat.jnativehook.mouse.NativeMouseEvent
import com.github.kwhat.jnativehook.mouse.NativeMouseListener
import java.util.logging.Level
import java.util.logging.Logger

/**
 * The shortcut that starts and ends Live from anywhere, Esc to stop ATOM while it works, and the user's clicks while
 * ATOM guides. On a Mac: ⌘⇧Space (Command, Shift and Space). On Windows and Linux: Ctrl+Alt+Space. Only these are
 * acted on; no other key or click is looked at, kept or sent anywhere.
 */
object Shortcut {
    fun mac(os: String = System.getProperty("os.name").orEmpty()) = os.lowercase().contains("mac")

    fun label(os: String = System.getProperty("os.name").orEmpty()): String = if (mac(os)) "⌘⇧Space" else "Ctrl+Alt+Space"

    /** Whether a key press with [keyCode] and [modifiers] (JNativeHook's) is the shortcut. */
    fun matches(keyCode: Int, modifiers: Int, mac: Boolean): Boolean {
        if (keyCode != NativeKeyEvent.VC_SPACE) return false
        val shift = (modifiers and NativeInputEvent.SHIFT_MASK) != 0
        val ctrl = (modifiers and NativeInputEvent.CTRL_MASK) != 0
        val alt = (modifiers and NativeInputEvent.ALT_MASK) != 0
        val meta = (modifiers and NativeInputEvent.META_MASK) != 0
        return if (mac) meta && shift && !ctrl && !alt else ctrl && alt && !shift && !meta
    }
}

/** The system-wide listener (JNativeHook). Started once; does nothing when the system does not allow it. */
object GlobalKeys {
    @Volatile
    private var started = false

    /** Key presses ATOM makes itself until this time (ms) are not the user's Esc. */
    @Volatile
    var selfUntil: Long = 0

    @Volatile
    var onShortcut: () -> Unit = {}

    @Volatile
    var onEsc: () -> Unit = {}

    /** A click by the user at a screen point (in the same points as the window's). */
    @Volatile
    var onClick: (Int, Int) -> Unit = { _, _ -> }

    /** Whether Esc and clicks matter now (Live is working or guiding); the shortcut always does. */
    @Volatile
    var watching: Boolean = false

    /** Starts listening; false when the system refused (no permission, no display). */
    @Synchronized
    fun start(): Boolean {
        if (started) return true
        if (System.getenv("ATOM_LIVE_NO_SHORTCUT") != null || java.awt.GraphicsEnvironment.isHeadless()) return false
        Logger.getLogger(GlobalScreen::class.java.getPackage().name).apply {
            level = Level.OFF
            useParentHandlers = false
        }
        return runCatching {
            GlobalScreen.registerNativeHook()
            val mac = Shortcut.mac()
            GlobalScreen.addNativeKeyListener(object : NativeKeyListener {
                override fun nativeKeyPressed(e: NativeKeyEvent) {
                    when {
                        Shortcut.matches(e.keyCode, e.modifiers, mac) -> onShortcut()
                        e.keyCode == NativeKeyEvent.VC_ESCAPE && watching && System.currentTimeMillis() > selfUntil -> onEsc()
                    }
                }
            })
            GlobalScreen.addNativeMouseListener(object : NativeMouseListener {
                override fun nativeMousePressed(e: NativeMouseEvent) {
                    if (!watching || System.currentTimeMillis() <= selfUntil) return
                    val s = pointScale
                    onClick((e.x / s).toInt(), (e.y / s).toInt())
                }
            })
            started = true
            true
        }.getOrDefault(false)
    }

    /** Marks ATOM's own input for the next moment, so it is not taken for the user's. */
    fun selfInput(ms: Long = 400) {
        selfUntil = System.currentTimeMillis() + ms
    }

    /**
     * Windows reports clicks in the screen's real pixels, the window in points scaled by the display setting; the
     * Mac and Linux report points already.
     */
    private val pointScale: Double by lazy {
        if (!System.getProperty("os.name").orEmpty().lowercase().startsWith("windows")) 1.0
        else runCatching {
            java.awt.GraphicsEnvironment.getLocalGraphicsEnvironment().defaultScreenDevice.defaultConfiguration.defaultTransform.scaleX
        }.getOrDefault(1.0).coerceAtLeast(1.0)
    }
}
