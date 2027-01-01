package atom.desktop

import com.sun.jna.Callback
import com.sun.jna.Function
import com.sun.jna.Native
import com.sun.jna.NativeLibrary
import com.sun.jna.Pointer
import com.sun.jna.Structure
import com.sun.jna.ptr.IntByReference
import java.util.concurrent.ConcurrentLinkedQueue

/**
 * What shows behind the window's content.
 *
 * - [Solid]: ATOM paints every pixel itself (Linux, Windows 10, off-screen pictures, or when a system call failed).
 * - [Vibrancy]: macOS. A blurred, tinted view of what is behind the window (the system's NSVisualEffectView), with
 *   ATOM's content running under the title bar and the traffic lights kept.
 * - [Mica]: Windows 11. The system's Mica material, tinted by the desktop picture.
 */
internal enum class Backdrop { Solid, Vibrancy, Mica }

/**
 * The see-through window background, through the system's own calls (JNA). Every step is checked and guarded: when
 * anything is missing or a call fails, the window stays [Backdrop.Solid] and ATOM paints it opaque, so a failure never
 * shows a black or empty window. ATOM_GLASS=off turns it off.
 */
internal object NativeGlass {
    private val osName = System.getProperty("os.name").orEmpty()
    val mac = osName.startsWith("Mac", ignoreCase = true)
    val windows = osName.startsWith("Windows", ignoreCase = true)
    private val off = System.getenv("ATOM_GLASS")?.trim()?.lowercase() in setOf("0", "off", "no", "false")

    /**
     * The backdrop to try for a new window, decided before it opens: on a Mac the window is made without the system's
     * frame (the frame comes back through [MacGlass]); on Windows the drawing surface must allow see-through pixels
     * from the start.
     */
    fun plan(): Backdrop = runCatching {
        when {
            off -> Backdrop.Solid
            mac && MacGlass.ready() -> Backdrop.Vibrancy
            windows && WinGlass.ready() -> Backdrop.Mica
            else -> Backdrop.Solid
        }
    }.getOrDefault(Backdrop.Solid)
}

/** A rectangle passed by value to Objective-C (NSRect: four doubles). */
@Structure.FieldOrder("x", "y", "width", "height")
class NativeRect(
    @JvmField var x: Double = 0.0,
    @JvmField var y: Double = 0.0,
    @JvmField var width: Double = 0.0,
    @JvmField var height: Double = 0.0,
) : Structure(), Structure.ByValue

/** Window margins for DwmExtendFrameIntoClientArea (four ints, passed by reference). */
@Structure.FieldOrder("left", "right", "top", "bottom")
class NativeMargins(
    @JvmField var left: Int = 0,
    @JvmField var right: Int = 0,
    @JvmField var top: Int = 0,
    @JvmField var bottom: Int = 0,
) : Structure()

/** The Windows version (RtlGetVersion's OSVERSIONINFOW). */
@Structure.FieldOrder("length", "major", "minor", "build", "platform", "service")
class NativeVersion : Structure() {
    @JvmField var length: Int = 0
    @JvmField var major: Int = 0
    @JvmField var minor: Int = 0
    @JvmField var build: Int = 0
    @JvmField var platform: Int = 0
    @JvmField var service: CharArray = CharArray(128)
}

/** Work posted to the Mac's main thread (dispatch_async_f). Public for JNA. */
interface MainThreadWork : Callback {
    fun invoke(context: Pointer?)
}

/**
 * The Objective-C runtime through JNA. objc_msgSend is always called with fixed arguments (never as a variadic
 * function): on Apple chips variadic arguments are passed differently and the call would read garbage.
 */
private object ObjC {
    private val lib: NativeLibrary by lazy { NativeLibrary.getInstance("objc") }
    private val msg: Function by lazy { lib.getFunction("objc_msgSend") }
    private val getClass: Function by lazy { lib.getFunction("objc_getClass") }
    private val register: Function by lazy { lib.getFunction("sel_registerName") }

    fun cls(name: String): Long = getClass.invokeLong(arrayOf<Any>(name))
    fun sel(name: String): Long = register.invokeLong(arrayOf<Any>(name))
    fun send(target: Long, selector: String, vararg args: Any): Long = msg.invokeLong(arrayOf<Any>(target, sel(selector), *args))
    fun sendBool(target: Long, selector: String, vararg args: Any): Boolean =
        (msg.invokeInt(arrayOf<Any>(target, sel(selector), *args)) and 0xFF) != 0

    /** Whether [target] answers [selector]: asked before every call that older systems may not have. */
    fun responds(target: Long, selector: String): Boolean = target != 0L && sendBool(target, "respondsToSelector:", sel(selector))

    fun string(nsString: Long): String? {
        if (nsString == 0L) return null
        val chars = send(nsString, "UTF8String")
        return if (chars == 0L) null else Pointer(chars).getString(0, "UTF-8")
    }
}

/** The Mac's main thread, where every window call must run. */
private object MacMain {
    private val system: NativeLibrary by lazy { NativeLibrary.getInstance("System") }
    private val queue: Pointer? by lazy { runCatching { system.getGlobalVariableAddress("_dispatch_main_q") }.getOrNull() }
    private val async: Function by lazy { system.getFunction("dispatch_async_f") }
    private val jobs = ConcurrentLinkedQueue<() -> Unit>()

    // Kept in a field for the life of the app: JNA frees a callback once nothing in Java holds it.
    private val work = object : MainThreadWork {
        override fun invoke(context: Pointer?) {
            while (true) {
                val job = jobs.poll() ?: break
                runCatching { job() }
            }
        }
    }

    fun ready(): Boolean = queue != null && runCatching { async }.isSuccess

    fun post(job: () -> Unit) {
        jobs += job
        async.invokeVoid(arrayOf<Any?>(queue, null, work))
    }
}

/**
 * Mac: ATOM's content runs edge to edge under a see-through title bar with the traffic lights, over an
 * NSVisualEffectView that blurs what is behind the window. The window is opened without the system frame and with a
 * see-through drawing surface (what Compose supports); the title bar and the blur view are then added natively.
 */
internal object MacGlass {
    private const val TITLED = 1L
    private const val CLOSABLE = 2L
    private const val MINIATURIZABLE = 4L
    private const val RESIZABLE = 8L
    private const val FULL_SIZE_CONTENT = 1L shl 15

    // NSVisualEffectView settings: the side bar material, blending with what is behind the window, and following
    // whether the window is active (a window in the background turns plain, as other Mac apps do).
    private const val MATERIAL_SIDEBAR = 7L
    private const val BLEND_BEHIND_WINDOW = 0L
    private const val STATE_FOLLOWS_WINDOW = 0L
    private const val RESIZE_WITH_PARENT = 18L // NSViewWidthSizable | NSViewHeightSizable
    private const val BELOW = -1L // NSWindowBelow

    @Volatile private var effect = 0L

    fun ready(): Boolean = runCatching {
        java.awt.Toolkit.getDefaultToolkit() // loads AppKit
        ObjC.cls("NSApplication") != 0L && ObjC.cls("NSVisualEffectView") != 0L && MacMain.ready()
    }.getOrDefault(false)

    /** Whether the Mac's "Reduce transparency" setting is on (then the system draws its glass opaque), or null. */
    fun reducedTransparency(): Boolean? = runCatching {
        val ws = ObjC.send(ObjC.cls("NSWorkspace"), "sharedWorkspace")
        if (ObjC.responds(ws, "accessibilityDisplayShouldReduceTransparency")) ObjC.sendBool(ws, "accessibilityDisplayShouldReduceTransparency") else null
    }.getOrNull()

    /** Styles the window titled [title] on the main thread and reports whether it worked. Safe to call again. */
    fun apply(window: java.awt.Window, title: String, dark: Boolean, done: (Boolean) -> Unit) {
        val width = window.width.toDouble()
        val height = window.height.toDouble()
        try {
            MacMain.post { done(runCatching { style(title, width, height, dark) }.getOrDefault(false)) }
        } catch (_: Throwable) {
            done(false)
        }
    }

    private fun find(title: String): Long {
        val app = ObjC.send(ObjC.cls("NSApplication"), "sharedApplication")
        val windows = if (app != 0L) ObjC.send(app, "windows") else 0L
        if (windows == 0L) return 0L
        val count = ObjC.send(windows, "count")
        for (i in 0L until count) {
            val w = ObjC.send(windows, "objectAtIndex:", i)
            if (w != 0L && ObjC.string(ObjC.send(w, "title")) == title) return w
        }
        // ATOM opens one window: when its title is not found (AWT may not pass it on), that one.
        return if (count == 1L) ObjC.send(windows, "objectAtIndex:", 0L) else 0L
    }

    private fun style(title: String, width: Double, height: Double, dark: Boolean): Boolean {
        val window = find(title)
        if (window == 0L) return false
        val needed = listOf(
            "styleMask", "setStyleMask:", "setTitlebarAppearsTransparent:", "setTitleVisibility:", "contentView",
            "setOpaque:", "setBackgroundColor:", "setHasShadow:", "invalidateShadow",
        )
        if (needed.any { !ObjC.responds(window, it) }) return false
        val mask = ObjC.send(window, "styleMask")
        val wanted = mask or TITLED or CLOSABLE or MINIATURIZABLE or RESIZABLE or FULL_SIZE_CONTENT
        if (mask != wanted) ObjC.send(window, "setStyleMask:", wanted)
        ObjC.send(window, "setTitlebarAppearsTransparent:", 1)
        ObjC.send(window, "setTitleVisibility:", 1L) // hidden: the side bar shows the name
        ObjC.send(window, "setOpaque:", 0)
        ObjC.send(window, "setBackgroundColor:", ObjC.send(ObjC.cls("NSColor"), "clearColor"))
        ObjC.send(window, "setHasShadow:", 1)
        // The glass and the traffic lights light or dark as ATOM is, whatever the app-wide setting says.
        if (ObjC.responds(window, "setAppearance:")) {
            val name = ObjC.send(ObjC.cls("NSString"), "stringWithUTF8String:", if (dark) "NSAppearanceNameDarkAqua" else "NSAppearanceNameAqua")
            val look = if (name != 0L) ObjC.send(ObjC.cls("NSAppearance"), "appearanceNamed:", name) else 0L
            if (look != 0L) ObjC.send(window, "setAppearance:", look)
        }
        // The blur view goes into the frame view (the content view's parent), under the content view: the content
        // view itself stays AWT's own, untouched. A new title style can swap the frame view, so this is re-checked.
        val content = ObjC.send(window, "contentView")
        val frame = if (content != 0L) ObjC.send(content, "superview") else 0L
        if (frame == 0L || !ObjC.responds(frame, "addSubview:positioned:relativeTo:")) return false
        if (effect == 0L) {
            val made = ObjC.send(ObjC.send(ObjC.cls("NSVisualEffectView"), "alloc"), "initWithFrame:", NativeRect(0.0, 0.0, width, height))
            if (made == 0L) return false
            ObjC.send(made, "setAutoresizingMask:", RESIZE_WITH_PARENT)
            if (ObjC.responds(made, "setMaterial:")) ObjC.send(made, "setMaterial:", MATERIAL_SIDEBAR)
            if (ObjC.responds(made, "setBlendingMode:")) ObjC.send(made, "setBlendingMode:", BLEND_BEHIND_WINDOW)
            if (ObjC.responds(made, "setState:")) ObjC.send(made, "setState:", STATE_FOLLOWS_WINDOW)
            effect = made
        }
        val parent = ObjC.send(effect, "superview")
        if (parent != frame) {
            if (parent != 0L) ObjC.send(effect, "removeFromSuperview")
            ObjC.send(frame, "addSubview:positioned:relativeTo:", effect, BELOW, content)
        }
        ObjC.send(window, "invalidateShadow")
        return true
    }
}

/**
 * Windows 11: the window's frame is extended over the whole window and given the Mica backdrop; Compose's drawing
 * surface lets see-through pixels show it. Windows 10 (and anything older than build 22000) stays solid.
 */
internal object WinGlass {
    private const val DWMWA_USE_IMMERSIVE_DARK_MODE = 20
    private const val DWMWA_SYSTEMBACKDROP_TYPE = 38
    private const val DWMWA_MICA_EFFECT = 1029 // Windows 11 before 22H2
    private const val DWMSBT_NONE = 1
    private const val DWMSBT_MAINWINDOW = 2 // Mica

    private val build: Int by lazy {
        runCatching {
            val v = NativeVersion()
            v.length = v.size()
            v.write()
            Function.getFunction("ntdll", "RtlGetVersion").invokeInt(arrayOf<Any>(v))
            v.read()
            v.build
        }.getOrDefault(0)
    }

    private fun dwm(name: String): Function = Function.getFunction("dwmapi", name, Function.ALT_CONVENTION)

    fun ready(): Boolean = build >= 22000 && runCatching { dwm("DwmSetWindowAttribute") }.isSuccess

    /**
     * Before the window exists: a drawing surface that keeps see-through pixels. Compose allows that only for a window
     * without a frame, so the frame is taken off for the switch and put back; the window's own background is opaque
     * black, which the system shows as clear where the frame is extended into the window.
     */
    fun prepare(window: androidx.compose.ui.awt.ComposeWindow): Boolean = runCatching {
        window.isUndecorated = true
        window.isTransparent = true
        window.background = java.awt.Color(0, 0, 0)
        window.isUndecorated = false
        // Black, not the toolkit's white, under the drawing surface: black is what the system shows as see-through.
        window.rootPane.background = java.awt.Color(0, 0, 0)
        window.contentPane.background = java.awt.Color(0, 0, 0)
        window.layeredPane.background = java.awt.Color(0, 0, 0)
        true
    }.getOrElse {
        runCatching { window.background = java.awt.Color(0, 0, 0) }
        false
    }

    /** After the window is on screen: Mica, with the title bar dark or light. True only when every call succeeded. */
    fun apply(window: java.awt.Window, dark: Boolean): Boolean {
        return runCatching { mica(window, dark) }.getOrDefault(false)
    }

    private fun mica(window: java.awt.Window, dark: Boolean): Boolean {
        val hwnd = Native.getWindowPointer(window) ?: return false
        setDark(window, dark)
        val all = NativeMargins(-1, -1, -1, -1)
        if (dwm("DwmExtendFrameIntoClientArea").invokeInt(arrayOf<Any>(hwnd, all)) != 0) return false
        val hr = if (build >= 22621) {
            dwm("DwmSetWindowAttribute").invokeInt(arrayOf<Any>(hwnd, DWMWA_SYSTEMBACKDROP_TYPE, IntByReference(DWMSBT_MAINWINDOW), 4))
        } else {
            dwm("DwmSetWindowAttribute").invokeInt(arrayOf<Any>(hwnd, DWMWA_MICA_EFFECT, IntByReference(1), 4))
        }
        if (hr != 0) {
            dwm("DwmExtendFrameIntoClientArea").invokeInt(arrayOf<Any>(hwnd, NativeMargins()))
            return false
        }
        return true
    }

    /** Takes Mica off again (the window then paints itself opaque). */
    fun remove(window: java.awt.Window) {
        runCatching {
            val hwnd = Native.getWindowPointer(window) ?: return
            dwm("DwmSetWindowAttribute").invokeInt(arrayOf<Any>(hwnd, DWMWA_SYSTEMBACKDROP_TYPE, IntByReference(DWMSBT_NONE), 4))
            dwm("DwmExtendFrameIntoClientArea").invokeInt(arrayOf<Any>(hwnd, NativeMargins()))
        }
    }

    /** The title bar (and Mica's tint) dark or light, following the app. */
    fun setDark(window: java.awt.Window, dark: Boolean) {
        runCatching {
            val hwnd = Native.getWindowPointer(window) ?: return
            dwm("DwmSetWindowAttribute").invokeInt(arrayOf<Any>(hwnd, DWMWA_USE_IMMERSIVE_DARK_MODE, IntByReference(if (dark) 1 else 0), 4))
        }
    }
}
