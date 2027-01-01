package atom.desktop

import java.awt.GraphicsEnvironment
import java.awt.SystemTray
import java.awt.Taskbar
import java.awt.TrayIcon

/**
 * A message from ATOM in the system's notifications (a reminder, a task that finished), through the tray icon Java
 * offers on macOS, Windows and most Linux desktops; where there is none, the window's own line is all there is. The
 * app's icon also asks for attention in the Dock or task bar.
 */
object Notify {
    @Volatile
    private var icon: TrayIcon? = null

    /** Shows [text] under [title]; false where the system has no notifications for Java. */
    @Synchronized
    fun show(title: String, text: String): Boolean = runCatching {
        if (GraphicsEnvironment.isHeadless()) return false
        runCatching { if (Taskbar.isTaskbarSupported()) Taskbar.getTaskbar().requestUserAttention(true, false) }
        if (!SystemTray.isSupported()) return false
        val tray = icon ?: run {
            val picture = object {}.javaClass.getResourceAsStream("/atom-icon.png")?.use { javax.imageio.ImageIO.read(it) } ?: return false
            TrayIcon(picture, "ATOM").also {
                it.isImageAutoSize = true
                SystemTray.getSystemTray().add(it)
                icon = it
            }
        }
        tray.displayMessage(title, text.take(MAX), TrayIcon.MessageType.NONE)
        true
    }.getOrDefault(false)

    private const val MAX = 240
}
