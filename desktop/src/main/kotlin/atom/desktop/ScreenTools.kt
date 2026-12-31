package atom.desktop

import atom.core.llm.ContentPart
import atom.core.llm.ToolSpec
import atom.core.tool.Risk
import atom.core.tool.Tool
import atom.core.tool.ToolContext
import atom.core.tool.ToolResult
import atom.core.tool.optBoolean
import atom.core.tool.optInt
import atom.core.tool.schema
import atom.core.tool.string
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import java.awt.GraphicsEnvironment
import java.awt.Rectangle
import java.awt.RenderingHints
import java.awt.Robot
import java.awt.Toolkit
import java.awt.datatransfer.DataFlavor
import java.awt.datatransfer.StringSelection
import java.awt.event.InputEvent
import java.awt.event.KeyEvent
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.util.Base64
import javax.imageio.ImageIO

/** What ATOM sees and does on this computer's screen; [RobotScreen] in use, a fake in tests. */
interface Screen {
    fun capture(): BufferedImage
    fun click(x: Int, y: Int, right: Boolean, double: Boolean)
    fun type(text: String)

    /** [keys] are key codes pressed together in order and let go in reverse, as in Ctrl+S. */
    fun press(keys: List<Int>)
    fun scroll(x: Int, y: Int, notches: Int)
}

/** The real screen, through java.awt.Robot. Text is pasted, so any language and symbol types as written. */
class RobotScreen : Screen {
    private val robot = Robot().apply { autoDelay = 20 }
    private val mac = System.getProperty("os.name").orEmpty().lowercase().contains("mac")

    override fun capture(): BufferedImage = robot.createScreenCapture(Rectangle(Toolkit.getDefaultToolkit().screenSize))

    override fun click(x: Int, y: Int, right: Boolean, double: Boolean) {
        robot.mouseMove(x, y)
        val button = if (right) InputEvent.BUTTON3_DOWN_MASK else InputEvent.BUTTON1_DOWN_MASK
        repeat(if (double) 2 else 1) {
            robot.mousePress(button)
            robot.mouseRelease(button)
        }
    }

    override fun type(text: String) {
        val clipboard = Toolkit.getDefaultToolkit().systemClipboard
        val before = runCatching { clipboard.getData(DataFlavor.stringFlavor) as? String }.getOrNull()
        clipboard.setContents(StringSelection(text), null)
        press(listOf(if (mac) KeyEvent.VK_META else KeyEvent.VK_CONTROL, KeyEvent.VK_V))
        robot.delay(300)
        if (before != null) clipboard.setContents(StringSelection(before), null)
    }

    override fun press(keys: List<Int>) {
        keys.forEach { robot.keyPress(it) }
        keys.reversed().forEach { robot.keyRelease(it) }
    }

    override fun scroll(x: Int, y: Int, notches: Int) {
        robot.mouseMove(x, y)
        robot.mouseWheel(notches)
    }

    companion object {
        /** The screen, or null when there is none to use (no display, or the system refuses). */
        fun orNull(): Screen? = if (GraphicsEnvironment.isHeadless()) null else runCatching { RobotScreen() }.getOrNull()
    }
}

/**
 * Seeing and using this computer's screen: a picture of it, then clicks, typing, keys and scrolling at places in
 * that picture. The picture is made smaller than the screen ([MAX_WIDTH]); places in it are scaled back here, so
 * the AI only ever works in the picture's pixels.
 */
class ScreenTools(private val screen: Screen, private val here: String = "this computer") {
    @Volatile
    private var scale = 1.0

    val tools: List<Tool> get() = listOf(look, click, type, key, scroll)

    private fun real(v: Int) = (v * scale).toInt()

    private val look = tool(
        "computer_screen",
        "See $here's screen now: a picture to find what to click. Places for computer_click and computer_scroll are " +
            "the picture's pixels, x from the left and y from the top. Look again after acting to check it worked.",
        Risk.Read,
        schema { },
    ) { _, _ ->
        val shot = screen.capture()
        scale = if (shot.width > MAX_WIDTH) shot.width.toDouble() / MAX_WIDTH else 1.0
        val w = (shot.width / scale).toInt()
        val h = (shot.height / scale).toInt()
        val small = if (scale == 1.0) shot else BufferedImage(w, h, BufferedImage.TYPE_INT_RGB).also { img ->
            val g = img.createGraphics()
            g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR)
            g.drawImage(shot, 0, 0, w, h, null)
            g.dispose()
        }
        val png = ByteArrayOutputStream().also { ImageIO.write(small, "png", it) }.toByteArray()
        val blank = isBlank(small)
        val text = "The screen, $w × $h." + if (blank) {
            " It came out blank: this system does not let apps see the screen (on Linux with Wayland, sign in to an " +
                "X11 session; on a Mac, allow ATOM in Settings › Privacy & Security › Screen Recording)."
        } else ""
        ToolResult(text, images = listOf(ContentPart.Image("image/png", Base64.getEncoder().encodeToString(png))), sensitive = true)
    }

    private val click = tool(
        "computer_click",
        "Click at a place in the last computer_screen picture. right=true for a right click, double=true for a double click.",
        Risk.Act,
        schema {
            integer("x", "Pixels from the left of the picture", required = true)
            integer("y", "Pixels from the top of the picture", required = true)
            boolean("right", "Right click")
            boolean("double", "Double click")
        },
    ) { args, _ ->
        val x = args.optInt("x") ?: return@tool ToolResult.error("Give x and y from the screen picture.")
        val y = args.optInt("y") ?: return@tool ToolResult.error("Give x and y from the screen picture.")
        screen.click(real(x), real(y), args.optBoolean("right") == true, args.optBoolean("double") == true)
        settle()
        ToolResult.ok("Clicked at $x, $y. Look at the screen to check what happened.")
    }

    private val type = tool(
        "computer_type",
        "Type text where the cursor is on $here (click the field first).",
        Risk.Act,
        schema { string("text", "The text to type", required = true) },
    ) { args, _ ->
        val text = args.string("text")
        if (text.length > MAX_TYPE) return@tool ToolResult.error("That is ${text.length} characters; type up to $MAX_TYPE at a time.")
        screen.type(text)
        settle()
        ToolResult.ok("Typed ${text.length} characters.")
    }

    private val key = tool(
        "computer_key",
        "Press a key or keys together on $here, e.g. \"enter\", \"tab\", \"esc\", \"ctrl+s\", \"cmd+space\", \"alt+f4\".",
        Risk.Act,
        schema { string("keys", "The keys, joined with +", required = true) },
    ) { args, _ ->
        val spec = args.string("keys")
        val codes = keyCodes(spec) ?: return@tool ToolResult.error("ATOM does not know the key in \"$spec\".")
        screen.press(codes)
        settle()
        ToolResult.ok("Pressed $spec.")
    }

    private val scroll = tool(
        "computer_scroll",
        "Scroll at a place in the last computer_screen picture: down with a positive amount, up with a negative one.",
        Risk.Act,
        schema {
            integer("x", "Pixels from the left of the picture", required = true)
            integer("y", "Pixels from the top of the picture", required = true)
            integer("amount", "Notches to scroll: 5 is about half a page")
        },
    ) { args, _ ->
        val x = args.optInt("x") ?: return@tool ToolResult.error("Give x and y from the screen picture.")
        val y = args.optInt("y") ?: return@tool ToolResult.error("Give x and y from the screen picture.")
        val n = (args.optInt("amount") ?: 5).coerceIn(-50, 50)
        screen.scroll(real(x), real(y), n)
        settle()
        ToolResult.ok("Scrolled ${if (n >= 0) "down" else "up"} ${kotlin.math.abs(n)} at $x, $y.")
    }

    private suspend fun settle() = delay(SETTLE_MS)

    companion object {
        const val MAX_WIDTH = 1366
        const val MAX_TYPE = 4000
        const val SETTLE_MS = 400L

        private val ALIASES = mapOf(
            "ctrl" to "CONTROL", "control" to "CONTROL", "cmd" to "META", "command" to "META", "meta" to "META",
            "super" to "WINDOWS", "win" to "WINDOWS", "windows" to "WINDOWS", "alt" to "ALT", "option" to "ALT",
            "opt" to "ALT", "shift" to "SHIFT", "esc" to "ESCAPE", "escape" to "ESCAPE", "return" to "ENTER",
            "enter" to "ENTER", "del" to "DELETE", "delete" to "DELETE", "backspace" to "BACK_SPACE",
            "pgup" to "PAGE_UP", "pageup" to "PAGE_UP", "pgdn" to "PAGE_DOWN", "pagedown" to "PAGE_DOWN",
            "space" to "SPACE", "tab" to "TAB", "up" to "UP", "down" to "DOWN", "left" to "LEFT", "right" to "RIGHT",
            "home" to "HOME", "end" to "END", "insert" to "INSERT",
        )

        /** "ctrl+shift+s" as key codes, or null when a part is not a key. */
        fun keyCodes(spec: String): List<Int>? {
            val parts = spec.lowercase().split('+').map { it.trim() }.filter { it.isNotEmpty() }
            if (parts.isEmpty() || parts.size > 5) return null
            return parts.map { p ->
                val name = ALIASES[p] ?: p.uppercase()
                if (!Regex("[A-Z0-9_]+").matches(name)) return null
                runCatching { KeyEvent::class.java.getField("VK_$name").getInt(null) }.getOrNull() ?: return null
            }
        }

        /** True when a picture is one colour, as a screen comes out where the system hides it from apps. */
        internal fun isBlank(img: BufferedImage): Boolean {
            val first = img.getRGB(0, 0)
            val stepX = maxOf(1, img.width / 40)
            val stepY = maxOf(1, img.height / 40)
            for (y in 0 until img.height step stepY) for (x in 0 until img.width step stepX) if (img.getRGB(x, y) != first) return false
            return true
        }
    }
}

private fun tool(
    name: String,
    description: String,
    risk: Risk,
    parameters: JsonObject,
    body: suspend (JsonObject, ToolContext) -> ToolResult,
): Tool = object : Tool {
    override val spec = ToolSpec(name, description, parameters)
    override val risk = risk
    override suspend fun run(args: JsonObject, ctx: ToolContext): ToolResult = withContext(Dispatchers.IO) { body(args, ctx) }
}
