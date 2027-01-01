package atom.desktop.live

import atom.desktop.ComputerTools
import atom.desktop.Screen
import atom.desktop.ScreenTools
import java.net.URI
import java.util.concurrent.TimeUnit

/**
 * Live's hands on the computer: the same clicks, typing, keys and scrolling as the chat's screen tools ([Screen]),
 * plus switching to an app by name and opening a link. [selfInput] is told before each key press, so the global Esc
 * that stops ATOM does not stop it when ATOM itself presses Esc.
 */
class Hands(
    private val screen: Screen,
    private val os: String = System.getProperty("os.name").orEmpty(),
    private val opener: (URI) -> Unit = { ComputerTools.openOnDesktop(it) },
    private val run: (List<String>) -> Int? = ::runQuietly,
    private val selfInput: () -> Unit = {},
) {
    private val mac get() = os.lowercase().contains("mac")
    private val windows get() = os.lowercase().startsWith("windows")

    fun click(x: Int, y: Int, right: Boolean, double: Boolean) {
        selfInput()
        screen.click(x, y, right, double)
    }

    fun type(text: String) {
        selfInput()
        screen.type(text)
    }

    /** Presses [spec] ("ctrl+s"); false when a part is not a key. */
    fun press(spec: String): Boolean {
        val codes = ScreenTools.keyCodes(spec) ?: return false
        selfInput()
        screen.press(codes)
        return true
    }

    fun scroll(x: Int, y: Int, notches: Int) = screen.scroll(x, y, notches)

    fun open(uri: URI) = opener(uri)

    /**
     * Brings the app called [name] to the front, opening it if needed: `open -a` on a Mac; elsewhere the system's own
     * search (the Windows key or the Super key, the name, Enter). Returns what happened, for the model.
     */
    fun openApp(name: String): String {
        val clean = name.trim()
        if (clean.isEmpty() || !SAFE_NAME.matches(clean)) return "Give the app's name in plain words, e.g. Safari or Notepad."
        if (mac) {
            val code = run(listOf("open", "-a", clean))
            return if (code == 0) "Opened $clean." else "There is no app called $clean on this Mac. Look for it in the Dock or Finder, or try its exact name."
        }
        val searched = runCatching {
            selfInput()
            screen.press(listOf(java.awt.event.KeyEvent.VK_WINDOWS))
            Thread.sleep(SEARCH_OPEN_MS)
            screen.type(clean)
            Thread.sleep(SEARCH_TYPE_MS)
            selfInput()
            screen.press(listOf(java.awt.event.KeyEvent.VK_ENTER))
        }
        if (searched.isFailure) return "This computer did not open its app search. Open $clean from the screen instead (look for its icon)."
        return "Searched for $clean ${if (windows) "in Start" else "in the app search"} and pressed Enter. Look at the screen to check it opened."
    }

    companion object {
        /** App names are words, digits, spaces and a few marks; nothing a command line could read as more. */
        private val SAFE_NAME = Regex("[\\p{L}\\p{N}][\\p{L}\\p{N} ._+&'-]{0,59}")
        private const val SEARCH_OPEN_MS = 450L
        private const val SEARCH_TYPE_MS = 600L

        private fun runQuietly(argv: List<String>): Int? = runCatching {
            val p = ProcessBuilder(argv).redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD).start()
            if (!p.waitFor(8, TimeUnit.SECONDS)) {
                p.destroyForcibly()
                null
            } else p.exitValue()
        }.getOrNull()
    }
}
