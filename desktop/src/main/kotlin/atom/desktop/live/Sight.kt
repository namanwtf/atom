package atom.desktop.live

import atom.desktop.Screen
import java.awt.AlphaComposite
import java.awt.BasicStroke
import java.awt.Color
import java.awt.Font
import java.awt.RenderingHints
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import javax.imageio.IIOImage
import javax.imageio.ImageIO
import javax.imageio.ImageWriteParam
import kotlin.math.abs

/** One control the system reports on screen, in screen points. */
data class UiElement(val role: String, val label: String, val x: Int, val y: Int, val w: Int, val h: Int, val secure: Boolean = false) {
    val centerX: Int get() = x + w / 2
    val centerY: Int get() = y + h / 2
}

/**
 * What the system itself can say about the screen, next to the picture: the app in front, the controls of its window
 * with their labels and places, the label under a point and whether the field with the keyboard is a password field.
 * On a Mac this is the accessibility API ([MacScreenReader]); on Windows the window in front ([WindowsScreenReader]);
 * elsewhere, or without permission, [None], and the picture with its grid is all Live uses.
 */
interface ScreenReader {
    val name: String
    fun frontApp(): String?
    fun controls(max: Int): List<UiElement>
    fun labelAt(x: Int, y: Int): String?
    fun focusedIsSecure(): Boolean

    object None : ScreenReader {
        override val name = "none"
        override fun frontApp(): String? = null
        override fun controls(max: Int): List<UiElement> = emptyList()
        override fun labelAt(x: Int, y: Int): String? = null
        override fun focusedIsSecure() = false
    }

    companion object {
        /** The best reader this computer allows now; [None] when there is none. Never throws. */
        fun forThisComputer(): ScreenReader {
            if (System.getenv("ATOM_LIVE_NO_READER") != null) return None
            val os = System.getProperty("os.name").orEmpty().lowercase()
            return runCatching {
                when {
                    os.contains("mac") -> MacScreenReader.orNull()
                    os.startsWith("windows") -> WindowsScreenReader()
                    else -> null
                }
            }.getOrNull() ?: None
        }
    }
}

/** A look at the screen for the model: a small JPEG, how it maps to the screen, and what the system said about it. */
class Frame(
    val jpeg: ByteArray,
    val width: Int,
    val height: Int,
    /** Screen points per picture pixel. */
    val scale: Double,
    /** The screen changed since the last look. */
    val changed: Boolean,
    val controls: List<UiElement>,
    val app: String?,
    /** The picture came out one colour: the system hides the screen from ATOM. */
    val blank: Boolean,
    internal val signature: IntArray,
) {
    fun toScreen(px: Int, py: Int): Pair<Int, Int> = (px * scale).toInt() to (py * scale).toInt()
    fun toPicture(sx: Int, sy: Int): Pair<Int, Int> = (sx / scale).toInt() to (sy / scale).toInt()
}

/**
 * Looking at the screen fast: one capture, ATOM's own bar and frame painted over (the model must not read or click
 * them), made small ([maxWidth]) and sent as a JPEG, with a light grid when the system gives no controls. A tiny grey
 * signature of each look tells whether the screen changed, so an unchanged screen is not sent again. Nothing is
 * written to disk; each picture lives only until the next request is sent.
 */
class Sight(
    private val screen: Screen,
    private val reader: () -> ScreenReader,
    /** ATOM's own windows on screen, as x, y, w, h in screen points. */
    private val own: () -> List<IntArray>,
    private val maxWidth: Int = MAX_WIDTH,
) {
    @Volatile
    private var last: IntArray? = null

    fun look(maxControls: Int = MAX_CONTROLS): Frame {
        val shot = screen.capture()
        val r = reader()
        val controls = runCatching { r.controls(maxControls) }.getOrDefault(emptyList())
        val app = runCatching { r.frontApp() }.getOrNull()
        return frame(shot, controls, app)
    }

    /** The signature of the screen now, ATOM's own marks painted over. */
    fun signatureNow(): IntArray = signature(mask(screen.capture(), own()))

    /** Whether the screen changed much since [since] (guide mode watches this between clicks). */
    fun movedFrom(since: IntArray, share: Double = 0.05): Boolean {
        val now = signatureNow()
        return cellsChanged(since, now) >= (now.size * share).toInt().coerceAtLeast(3)
    }

    internal fun frame(shot: BufferedImage, controls: List<UiElement>, app: String?): Frame {
        val masked = mask(shot, own())
        val sig = signature(masked)
        val before = last
        last = sig
        val scale = if (masked.width > maxWidth) masked.width.toDouble() / maxWidth else 1.0
        val small = shrink(masked, scale)
        // Told before the grid goes on: a one-colour screen means the system hides it from ATOM.
        val blank = atom.desktop.ScreenTools.isBlank(small)
        if (controls.isEmpty()) drawGrid(small)
        return Frame(
            jpeg = jpeg(small), width = small.width, height = small.height, scale = scale,
            changed = before == null || cellsChanged(before, sig) >= CHANGED_CELLS,
            controls = controls, app = app, blank = blank, signature = sig,
        )
    }

    /** Forgets the last look, so the next one counts as changed (a new request, a new session). */
    fun reset() {
        last = null
    }

    companion object {
        const val MAX_WIDTH = 1280
        const val MAX_CONTROLS = 120
        const val GRID = 100
        private const val SIG_W = 48
        private const val SIG_H = 27

        /** Cells (of [SIG_W] × [SIG_H]) that must change for a new look to count as a changed screen: a blinking cursor is one. */
        const val CHANGED_CELLS = 3
        private const val CELL_DIFF = 18

        /** [img] with each rectangle in [rects] painted over in a flat grey, labelled as ATOM's. */
        fun mask(img: BufferedImage, rects: List<IntArray>): BufferedImage {
            if (rects.isEmpty()) return img
            val out = BufferedImage(img.width, img.height, BufferedImage.TYPE_INT_RGB)
            val g = out.createGraphics()
            g.drawImage(img, 0, 0, null)
            g.color = Color(0x2A, 0x2A, 0x2F)
            rects.forEach { r -> g.fillRect(r[0], r[1], r[2], r[3]) }
            g.color = Color(0x9A, 0x9A, 0xA2)
            g.font = Font(Font.SANS_SERIF, Font.PLAIN, 11)
            rects.filter { it[2] >= 60 && it[3] >= 14 }.forEach { r -> g.drawString("ATOM", r[0] + 6, r[1] + minOf(r[3] - 3, 13)) }
            g.dispose()
            return out
        }

        fun shrink(img: BufferedImage, scale: Double): BufferedImage {
            val w = (img.width / scale).toInt().coerceAtLeast(1)
            val h = (img.height / scale).toInt().coerceAtLeast(1)
            val out = BufferedImage(w, h, BufferedImage.TYPE_INT_RGB)
            val g = out.createGraphics()
            g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR)
            g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_SPEED)
            g.drawImage(img, 0, 0, w, h, null)
            g.dispose()
            return out
        }

        /** A faint grid every [GRID] picture pixels, numbered at the top and left edges, for finding places. */
        fun drawGrid(img: BufferedImage) {
            val g = img.createGraphics()
            g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON)
            g.composite = AlphaComposite.getInstance(AlphaComposite.SRC_OVER, 0.28f)
            g.color = Color(0xFF, 0x3D, 0x9A)
            g.stroke = BasicStroke(1f)
            for (x in GRID until img.width step GRID) g.drawLine(x, 0, x, img.height)
            for (y in GRID until img.height step GRID) g.drawLine(0, y, img.width, y)
            g.composite = AlphaComposite.getInstance(AlphaComposite.SRC_OVER, 0.85f)
            g.font = Font(Font.SANS_SERIF, Font.BOLD, 10)
            for (x in GRID until img.width step GRID) label(g, "$x", x + 2, 1)
            for (y in GRID until img.height step GRID) label(g, "$y", 1, y + 1)
            g.dispose()
        }

        private fun label(g: java.awt.Graphics2D, text: String, x: Int, y: Int) {
            val w = g.fontMetrics.stringWidth(text) + 4
            g.color = Color(0xFF, 0x3D, 0x9A)
            g.fillRect(x, y, w, 12)
            g.color = Color.WHITE
            g.drawString(text, x + 2, y + 10)
        }

        fun jpeg(img: BufferedImage, quality: Float = 0.72f): ByteArray {
            val writer = ImageIO.getImageWritersByFormatName("jpeg").next()
            val out = ByteArrayOutputStream()
            ImageIO.createImageOutputStream(out).use { stream ->
                writer.output = stream
                val param = writer.defaultWriteParam.apply {
                    compressionMode = ImageWriteParam.MODE_EXPLICIT
                    compressionQuality = quality
                }
                writer.write(null, IIOImage(img, null, null), param)
            }
            writer.dispose()
            return out.toByteArray()
        }

        /** The picture as [SIG_W] × [SIG_H] grey cells. */
        fun signature(img: BufferedImage): IntArray {
            val small = BufferedImage(SIG_W, SIG_H, BufferedImage.TYPE_INT_RGB)
            val g = small.createGraphics()
            g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR)
            g.drawImage(img, 0, 0, SIG_W, SIG_H, null)
            g.dispose()
            return IntArray(SIG_W * SIG_H) { i ->
                val rgb = small.getRGB(i % SIG_W, i / SIG_W)
                ((rgb shr 16 and 0xFF) * 3 + (rgb shr 8 and 0xFF) * 6 + (rgb and 0xFF)) / 10
            }
        }

        fun cellsChanged(a: IntArray, b: IntArray): Int {
            if (a.size != b.size) return a.size.coerceAtLeast(b.size)
            var n = 0
            for (i in a.indices) if (abs(a[i] - b[i]) > CELL_DIFF) n++
            return n
        }
    }
}
