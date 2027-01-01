package atom.desktop.live

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.window.WindowDraggableArea
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.awt.ComposeWindow
import androidx.compose.ui.awt.SwingWindow
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.WindowPosition
import androidx.compose.ui.window.WindowState
import androidx.compose.ui.window.rememberWindowState
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import java.awt.Color as AwtColor
import java.awt.GraphicsEnvironment
import java.awt.Rectangle
import java.awt.Window as AwtWindow
import java.awt.geom.Area

/**
 * Where the rest of the app reaches Live: the window's Live button, the global shortcut and the linked phone. Set
 * once the window opens; null in tests and on the command line.
 */
object DesktopLive {
    @Volatile
    var controller: LiveController? = null

    /** Makes the session for the app's window; [ai] is the AI chosen in the window. */
    fun open(scope: kotlinx.coroutines.CoroutineScope, ai: () -> atom.desktop.DesktopAi?): LiveController =
        LiveController(scope, ai).also { controller = it }

    /** The window's Live button: ATOM's own window steps aside, so ATOM sees the user's apps, and Live starts. */
    fun startFromWindow() {
        val live = controller ?: return
        java.awt.EventQueue.invokeLater {
            java.awt.Frame.getFrames().filter { it.isVisible && it.title == "ATOM" }.forEach { it.extendedState = it.extendedState or java.awt.Frame.ICONIFIED }
        }
        live.start()
    }

    fun close() {
        controller?.end()
        controller = null
    }
}

/** Live's windows for the session [DesktopLive.open] made; nothing when there is none. */
@Composable
fun LiveWindows() {
    DesktopLive.controller?.let { LiveWindows(it) }
}

/** The primary screen's size and top-left corner in points. */
internal fun screenBounds(): Rectangle = runCatching {
    GraphicsEnvironment.getLocalGraphicsEnvironment().defaultScreenDevice.defaultConfiguration.bounds
}.getOrDefault(Rectangle(0, 0, 1440, 900))

/**
 * ATOM Live's windows, inside the app's `application { }`: the pill (always on top, see-through, draggable), the
 * frame round the screen while ATOM uses it, and guide mode's highlight. The frame and the highlight let clicks
 * through everywhere but their painted parts, and the highlight's ring is hollow, so the user clicks the real control.
 */
@Composable
fun LiveWindows(live: LiveController) {
    val ui by live.ui.collectAsState()
    LaunchedEffect(Unit) {
        GlobalKeys.onShortcut = { live.toggle() }
        GlobalKeys.onEsc = { live.stopStep() }
        GlobalKeys.onClick = { x, y -> live.userClicked(x, y) }
        GlobalKeys.start()
    }
    if (!ui.on) return
    val screen = remember { screenBounds() }
    PillWindow(live, ui, screen)
    if (ui.controlling) FrameWindow(live, ui, screen)
    ui.guide?.let { GuideWindow(live, it, screen) }
}

@Composable
private fun PillWindow(live: LiveController, ui: LiveUi, screen: Rectangle) {
    val state: WindowState = rememberWindowState(
        size = DpSize(PILL_WIDTH, 420.dp),
        position = WindowPosition((screen.x + (screen.width - PILL_WIDTH.value.toInt()) / 2).dp, (screen.y + screen.height - 300).dp),
    )
    var typed by remember { mutableStateOf("") }
    val actions = remember(live) { ControllerActions(live) }
    Window(
        onCloseRequest = { live.end() },
        state = state,
        title = "ATOM Live",
        undecorated = true,
        transparent = true,
        resizable = false,
        alwaysOnTop = true,
        onPreviewKeyEvent = { e ->
            if (e.type == KeyEventType.KeyDown && e.key == Key.Escape) {
                live.stopStep()
                true
            } else false
        },
    ) {
        // The window fits the pill exactly, so nothing see-through sits over the screen; it grows up from the bottom.
        val win = window
        val density = LocalDensity.current.density
        Box(
            Modifier.wrapContentHeight(Alignment.Bottom, unbounded = true).onSizeChanged { px ->
                val w = (px.width / density).toInt()
                val h = (px.height / density).toInt()
                if (w <= 0 || h <= 0) return@onSizeChanged
                val bottom = win.y + win.height
                if (win.width != w || win.height != h) {
                    win.setSize(w, h)
                    win.setLocation(win.x, (bottom - h).coerceAtLeast(screen.y))
                }
                live.setOwn(LiveController.PILL_WINDOW, listOf(intArrayOf(win.x, win.y, w, h)))
            },
        ) {
            WindowDraggableArea {
                LivePill(ui, actions, typed, { typed = it })
            }
        }
        DisposableEffect(win) {
            val l = object : java.awt.event.ComponentAdapter() {
                override fun componentMoved(e: java.awt.event.ComponentEvent) {
                    live.setOwn(LiveController.PILL_WINDOW, listOf(intArrayOf(win.x, win.y, win.width, win.height)))
                }
            }
            win.addComponentListener(l)
            onDispose {
                win.removeComponentListener(l)
                live.setOwn(LiveController.PILL_WINDOW, emptyList())
            }
        }
    }
}

/** A window over the whole screen that takes no focus and lets every click through but its [shape]. */
private fun overlayWindow(screen: Rectangle): ComposeWindow = ComposeWindow().apply {
    isUndecorated = true
    isTransparent = true
    isAlwaysOnTop = true
    type = AwtWindow.Type.UTILITY
    focusableWindowState = false
    isAutoRequestFocus = false
    background = AwtColor(0, 0, 0, 0)
    bounds = screen
    title = "ATOM"
}

private fun shapeOf(rects: List<IntArray>): Area = Area().apply { rects.forEach { add(Area(Rectangle(it[0], it[1], it[2], it[3]))) } }

@Composable
private fun FrameWindow(live: LiveController, ui: LiveUi, screen: Rectangle) {
    SwingWindow(
        visible = true,
        create = { overlayWindow(screen) },
        dispose = {
            live.setOwn(LiveController.BORDER_WINDOW, emptyList())
            it.dispose()
        },
        update = { w ->
            val rects = frameRects(screen.width, screen.height)
            w.shape = shapeOf(rects)
            live.setOwn(LiveController.BORDER_WINDOW, rects.map { intArrayOf(it[0] + screen.x, it[1] + screen.y, it[2], it[3]) })
        },
    ) {
        ControlFrame(ui.shortcut)
    }
}

@Composable
private fun GuideWindow(live: LiveController, mark: GuideMark, screen: Rectangle) {
    // The mark is in screen points; the window starts at the screen's corner.
    val local = mark.copy(x = mark.x - screen.x, y = mark.y - screen.y)
    SwingWindow(
        visible = true,
        create = { overlayWindow(screen) },
        dispose = {
            live.setOwn(LiveController.GUIDE_WINDOW, emptyList())
            it.dispose()
        },
        update = { w ->
            val rects = guideRects(local, screen.width, screen.height)
            w.shape = shapeOf(rects)
            live.setOwn(LiveController.GUIDE_WINDOW, rects.map { intArrayOf(it[0] + screen.x, it[1] + screen.y, it[2], it[3]) })
        },
    ) {
        GuideLayer(local, screen.width, screen.height)
    }
}

private class ControllerActions(private val live: LiveController) : LiveActions {
    override fun send(text: String) = live.submit(text)
    override fun stop() = live.stopStep()
    override fun mute() = live.toggleMute()
    override fun end() = live.end()
    override fun answer(yes: Boolean) = live.answer(yes)
    override fun done() = live.guideDone()
    override fun mode(mode: LiveMode) = live.setMode(mode)
    override fun settings(pane: SettingsPane) = live.openSettings(pane)
}
