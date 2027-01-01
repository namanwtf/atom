package atom.desktop.live

import com.sun.jna.Library
import com.sun.jna.Memory
import com.sun.jna.Native
import com.sun.jna.NativeLibrary
import com.sun.jna.Pointer
import com.sun.jna.ptr.PointerByReference

/** macOS CoreFoundation, the little of it the accessibility reader needs. */
@Suppress("FunctionName")
internal interface CoreFoundation : Library {
    fun CFStringCreateWithCString(alloc: Pointer?, text: String, encoding: Int): Pointer?
    fun CFStringGetLength(s: Pointer): Long
    fun CFStringGetCString(s: Pointer, buffer: ByteArray, size: Long, encoding: Int): Byte
    fun CFGetTypeID(p: Pointer): Long
    fun CFStringGetTypeID(): Long
    fun CFArrayGetTypeID(): Long
    fun CFArrayGetCount(a: Pointer): Long
    fun CFArrayGetValueAtIndex(a: Pointer, i: Long): Pointer?
    fun CFBooleanGetTypeID(): Long
    fun CFBooleanGetValue(b: Pointer): Byte
    fun CFRelease(p: Pointer)

    companion object {
        const val UTF8 = 0x08000100
    }
}

/** macOS accessibility (ApplicationServices) and screen-capture permission (CoreGraphics). */
@Suppress("FunctionName")
internal interface MacAccess : Library {
    fun AXIsProcessTrusted(): Byte
    fun AXUIElementCreateSystemWide(): Pointer?
    fun AXUIElementCopyAttributeValue(element: Pointer, attribute: Pointer, value: PointerByReference): Int
    fun AXUIElementCopyElementAtPosition(app: Pointer, x: Float, y: Float, element: PointerByReference): Int
    fun AXUIElementSetMessagingTimeout(element: Pointer, seconds: Float): Int
    fun AXValueGetValue(value: Pointer, type: Int, out: Pointer): Byte
    fun AXValueGetTypeID(): Long
}

@Suppress("FunctionName")
internal interface MacGraphics : Library {
    fun CGPreflightScreenCaptureAccess(): Byte
    fun CGRequestScreenCaptureAccess(): Byte
}

/** The Mac's own frameworks, loaded once on first use; null off a Mac or when they do not load. */
internal object MacNative {
    val cf: CoreFoundation? by lazy { load("CoreFoundation", CoreFoundation::class.java) }
    val ax: MacAccess? by lazy { load("ApplicationServices", MacAccess::class.java) }
    val cg: MacGraphics? by lazy { load("CoreGraphics", MacGraphics::class.java) }

    private fun <T : Library> load(name: String, type: Class<T>): T? {
        if (!System.getProperty("os.name").orEmpty().lowercase().contains("mac")) return null
        return runCatching { Native.load(name, type) }.getOrNull()
    }

    /** Whether ATOM may use the Mac through accessibility (Settings › Privacy & Security › Accessibility). */
    fun accessibilityAllowed(): Boolean? = runCatching { ax?.AXIsProcessTrusted()?.let { it.toInt() != 0 } }.getOrNull()

    /** Whether ATOM may see the screen (Settings › Privacy & Security › Screen Recording); null when unknown. */
    fun screenAllowed(): Boolean? = runCatching { cg?.CGPreflightScreenCaptureAccess()?.let { it.toInt() != 0 } }.getOrNull()

    /** Asks the Mac to show its Screen Recording question once. */
    fun askForScreen() {
        runCatching { cg?.CGRequestScreenCaptureAccess() }
    }

    /**
     * The microphone permission (AVCaptureDevice authorizationStatusForMediaType:): 0 not asked yet, 1 restricted,
     * 2 denied, 3 allowed; null when it cannot be read.
     */
    fun microphoneStatus(): Int? = runCatching { askMicrophoneStatus() }.getOrNull()

    private fun askMicrophoneStatus(): Int? {
        val f = this.cf ?: return null
        NativeLibrary.getInstance("AVFoundation")
        val objc = NativeLibrary.getInstance("objc")
        val cls = objc.getFunction("objc_getClass").invokePointer(arrayOf<Any?>("AVCaptureDevice")) ?: return null
        val sel = objc.getFunction("sel_registerName").invokePointer(arrayOf<Any?>("authorizationStatusForMediaType:")) ?: return null
        val audio = f.CFStringCreateWithCString(null, "soun", CoreFoundation.UTF8) ?: return null
        return try {
            objc.getFunction("objc_msgSend").invokeLong(arrayOf<Any?>(cls, sel, audio)).toInt()
        } finally {
            f.CFRelease(audio)
        }
    }

    /** [s] (a CFString) as Kotlin text. */
    fun string(cf: CoreFoundation, s: Pointer): String? {
        if (cf.CFGetTypeID(s) != cf.CFStringGetTypeID()) return null
        val len = cf.CFStringGetLength(s)
        if (len <= 0) return ""
        val size = (len * 4 + 1).coerceAtMost(64_000)
        val buf = ByteArray(size.toInt())
        if (cf.CFStringGetCString(s, buf, size, CoreFoundation.UTF8).toInt() == 0) return null
        val end = buf.indexOf(0).let { if (it < 0) buf.size else it }
        return String(buf, 0, end, Charsets.UTF_8)
    }
}

/**
 * The Mac's accessibility API through JNA: the focused app's focused window, walked to a depth and count limit for
 * buttons, fields, links and other controls with a label, with their frames in screen points (the same as the
 * picture's before it is made small). Only used once ATOM is allowed under Accessibility. Every call has a short
 * timeout, so an app that does not answer cannot hold Live up.
 */
internal class MacScreenReader private constructor(private val cf: CoreFoundation, private val ax: MacAccess) : ScreenReader {
    override val name = "macOS accessibility"

    private val system: Pointer = checkNotNull(ax.AXUIElementCreateSystemWide()).also { ax.AXUIElementSetMessagingTimeout(it, 0.4f) }
    private val names = HashMap<String, Pointer>()

    private fun attr(name: String): Pointer = synchronized(names) {
        names.getOrPut(name) { checkNotNull(cf.CFStringCreateWithCString(null, name, CoreFoundation.UTF8)) }
    }

    /** The value of [name] on [element], retained (the caller releases it), or null. */
    private fun copy(element: Pointer, name: String): Pointer? {
        val out = PointerByReference()
        val err = ax.AXUIElementCopyAttributeValue(element, attr(name), out)
        return if (err == 0) out.value else null
    }

    private fun text(element: Pointer, name: String): String? {
        val v = copy(element, name) ?: return null
        return try {
            MacNative.string(cf, v)?.trim()?.takeIf { it.isNotEmpty() }
        } finally {
            cf.CFRelease(v)
        }
    }

    private fun point(element: Pointer, name: String, type: Int): Pair<Double, Double>? {
        val v = copy(element, name) ?: return null
        return try {
            if (cf.CFGetTypeID(v) != ax.AXValueGetTypeID()) return null
            val mem = Memory(16)
            if (ax.AXValueGetValue(v, type, mem).toInt() == 0) null else mem.getDouble(0) to mem.getDouble(8)
        } finally {
            cf.CFRelease(v)
        }
    }

    private fun label(e: Pointer): String? =
        text(e, "AXTitle") ?: text(e, "AXDescription") ?: text(e, "AXValue") ?: text(e, "AXPlaceholderValue") ?: text(e, "AXHelp")

    override fun frontApp(): String? {
        val app = copy(system, "AXFocusedApplication") ?: return null
        return try {
            text(app, "AXTitle")
        } finally {
            cf.CFRelease(app)
        }
    }

    override fun controls(max: Int): List<UiElement> {
        val out = ArrayList<UiElement>()
        val app = copy(system, "AXFocusedApplication") ?: return out
        try {
            val win = copy(app, "AXFocusedWindow") ?: return out
            try {
                val deadline = System.currentTimeMillis() + WALK_MS
                walk(win, 0, out, max, intArrayOf(0), deadline)
            } finally {
                cf.CFRelease(win)
            }
        } finally {
            cf.CFRelease(app)
        }
        return out
    }

    private fun walk(e: Pointer, depth: Int, out: MutableList<UiElement>, max: Int, visited: IntArray, deadline: Long) {
        if (out.size >= max || depth > MAX_DEPTH || ++visited[0] > MAX_VISIT || System.currentTimeMillis() > deadline) return
        val role = text(e, "AXRole").orEmpty()
        if (role in CONTROLS) {
            val l = label(e)
            val pos = point(e, "AXPosition", AX_POINT)
            val size = point(e, "AXSize", AX_SIZE)
            if (l != null && pos != null && size != null && size.first >= 2 && size.second >= 2) {
                out += UiElement(
                    role.removePrefix("AX"), l.take(MAX_LABEL), pos.first.toInt(), pos.second.toInt(), size.first.toInt(), size.second.toInt(),
                    secure = role == "AXSecureTextField" || text(e, "AXSubrole") == "AXSecureTextField",
                )
            }
        }
        val kids = copy(e, "AXChildren") ?: return
        try {
            if (cf.CFGetTypeID(kids) != cf.CFArrayGetTypeID()) return
            val n = cf.CFArrayGetCount(kids)
            for (i in 0 until n) {
                val child = cf.CFArrayGetValueAtIndex(kids, i) ?: continue
                walk(child, depth + 1, out, max, visited, deadline)
                if (out.size >= max) break
            }
        } finally {
            cf.CFRelease(kids)
        }
    }

    override fun labelAt(x: Int, y: Int): String? {
        val out = PointerByReference()
        if (ax.AXUIElementCopyElementAtPosition(system, x.toFloat(), y.toFloat(), out) != 0) return null
        val e = out.value ?: return null
        try {
            label(e)?.let { return it.take(MAX_LABEL) }
            val parent = copy(e, "AXParent") ?: return null
            return try {
                label(parent)?.take(MAX_LABEL)
            } finally {
                cf.CFRelease(parent)
            }
        } finally {
            cf.CFRelease(e)
        }
    }

    override fun focusedIsSecure(): Boolean {
        val e = copy(system, "AXFocusedUIElement") ?: return false
        return try {
            text(e, "AXRole") == "AXSecureTextField" || text(e, "AXSubrole") == "AXSecureTextField"
        } finally {
            cf.CFRelease(e)
        }
    }

    companion object {
        private const val AX_POINT = 1
        private const val AX_SIZE = 2
        private const val MAX_DEPTH = 14
        private const val MAX_VISIT = 900
        private const val WALK_MS = 450L
        private const val MAX_LABEL = 80

        private val CONTROLS = setOf(
            "AXButton", "AXTextField", "AXSecureTextField", "AXTextArea", "AXLink", "AXCheckBox", "AXRadioButton",
            "AXPopUpButton", "AXMenuButton", "AXMenuItem", "AXMenuBarItem", "AXTab", "AXComboBox", "AXSearchField",
            "AXSlider", "AXDisclosureTriangle", "AXCell", "AXRow", "AXStaticText", "AXImage", "AXIncrementor",
        )

        /** The reader, or null when this is not a Mac or ATOM is not allowed under Accessibility. */
        fun orNull(): MacScreenReader? {
            val cf = MacNative.cf ?: return null
            val ax = MacNative.ax ?: return null
            if (MacNative.accessibilityAllowed() != true) return null
            return runCatching { MacScreenReader(cf, ax) }.getOrNull()
        }
    }
}

/**
 * Windows: the title of the window in front (which app the user is in). Reading each control through UI Automation
 * is the next step ([ScreenReader.controls] stays empty until then), so the picture with its grid guides the clicks.
 */
internal class WindowsScreenReader : ScreenReader {
    override val name = "Windows window titles"

    override fun frontApp(): String? = runCatching {
        val user32 = com.sun.jna.platform.win32.User32.INSTANCE
        val buf = CharArray(512)
        val n = user32.GetForegroundWindow()?.let { user32.GetWindowText(it, buf, buf.size) } ?: 0
        String(buf, 0, n.coerceIn(0, buf.size)).trim().takeIf { it.isNotEmpty() }
    }.getOrNull()

    override fun controls(max: Int): List<UiElement> = emptyList()
    override fun labelAt(x: Int, y: Int): String? = null
    override fun focusedIsSecure(): Boolean = false
}
