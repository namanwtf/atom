package atom.core.ocr

import atom.core.ondevice.TextModels
import atom.core.ondevice.TextShapes.DET_SIDE
import atom.core.ondevice.TextShapes.REC_HEIGHT
import atom.core.ondevice.TextShapes.REC_STEPS
import atom.core.ondevice.TextShapes.REC_WIDTH
import atom.core.ondevice.TextShapes.VOCABULARY
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** One line of text read from an image, with its box in the image's pixels. */
data class TextLine(val text: String, val left: Int, val top: Int, val right: Int, val bottom: Int, val confidence: Float) {
    val centerX: Int get() = (left + right) / 2
    val centerY: Int get() = (top + bottom) / 2
}

/**
 * Reads the text in a picture (a screenshot) on the phone: the detector marks where text is, the boxes are found in
 * its map, and the recognizer reads each box. The networks run in [models]; everything else is here, so it is tested
 * on the JVM.
 *
 * The models take a 640 x 640 square. A phone screen is scaled so its short side is 640 and read in overlapping
 * squares, so small text stays large enough to read. Each line is read from the full-size picture, cut into pieces
 * at gaps between words when it is wider than the recognizer takes.
 *
 * Preprocessing follows the models' published contract (litert-community/PP-OCRv6-Small-LiteRT, INTEGRATION.md):
 * detector ImageNet-style mean/std with the channels in BGR order, recognizer height 48, (v - 127.5) / 127.5, BGR,
 * zero right padding; box threshold 0.2, box score 0.45, unclip ratio 1.4. Boxes here are upright rectangles, which
 * suits screens; tilted text in photos is read less well.
 */
class TextReader(private val models: TextModels, private val vocabulary: List<String>) {

    init {
        require(vocabulary.size == VOCABULARY) { "the vocabulary has ${vocabulary.size} entries, not $VOCABULARY" }
    }

    /** What the last [read] did, for the phone tests and the log: how long each stage took and what it found. */
    class Stats {
        var tiles = 0
        var blankTiles = 0
        var detectMs = 0L
        var detectMax = 0f
        var rawBoxes = 0
        var boxes = 0
        var recognized = 0
        var recognizeMs = 0L
        var stoppedEarly = false
        val texts = ArrayList<String>()

        /** Times and counts only: never the text read, since this goes to the phone's log. */
        override fun toString(): String =
            "tiles=$tiles blank=$blankTiles detect=${detectMs}ms max=${"%.2f".format(java.util.Locale.US, detectMax)} boxes=$rawBoxes/$boxes " +
                "recognized=$recognized in ${recognizeMs}ms early=$stoppedEarly"

        /** [toString] plus the first texts read, for the phone tests only. */
        fun withTexts(): String = "$this texts=${texts.take(8)}"
    }

    @Volatile
    var lastStats: Stats = Stats()
        private set

    private var stats = Stats()

    private val detIn = FloatArray(3 * DET_SIDE * DET_SIDE)
    private val detOut = FloatArray(DET_SIDE * DET_SIDE)
    private val recIn = FloatArray(3 * REC_HEIGHT * REC_WIDTH)
    private val recOut = FloatArray(REC_STEPS * VOCABULARY)

    /**
     * Runs each model once on a blank input and returns how long that took, in ms. The runtime prepares its kernels
     * on the first run, which can take longer than a whole read; doing it when the models load keeps that out of
     * the first read's time limit.
     */
    fun warmUp(): Long {
        val t0 = System.nanoTime()
        detIn.fill(0f)
        recIn.fill(0f)
        models.detect(detIn, detOut)
        models.recognize(recIn, recOut)
        return (System.nanoTime() - t0) / 1_000_000
    }

    /**
     * The lines in [argb] ([width] x [height] packed 0xAARRGGBB pixels), top to bottom, left to right. Stops early,
     * with what it has, once [deadlineNanos] (System.nanoTime) has passed or [maxLines] lines are read.
     */
    fun read(
        argb: IntArray,
        width: Int,
        height: Int,
        maxLines: Int = MAX_LINES,
        deadlineNanos: Long = Long.MAX_VALUE,
    ): List<TextLine> {
        require(width > 0 && height > 0 && argb.size >= width * height) { "bad image ${width}x$height" }
        val image = Image(argb, width, height)
        val scale = min(1f, DET_SIDE.toFloat() / min(width, height))
        // Less a hair, so 1080 x (640 / 1080) is 640, not 641 by rounding.
        val scaledW = ceil(width * scale - 0.01f).toInt()
        val scaledH = ceil(height * scale - 0.01f).toInt()
        stats = Stats()
        val boxes = ArrayList<Box>()
        for (ty in tileStarts(scaledH)) for (tx in tileStarts(scaledW)) {
            if (System.nanoTime() > deadlineNanos) {
                stats.stoppedEarly = true
                break
            }
            if (!fillDetector(image, scale, tx, ty)) {
                // One flat colour: no text to find, so the detector is not run.
                stats.blankTiles++
                continue
            }
            val t0 = System.nanoTime()
            models.detect(detIn, detOut)
            stats.detectMs += (System.nanoTime() - t0) / 1_000_000
            stats.tiles++
            for (v in detOut) if (v > stats.detectMax) stats.detectMax = v
            for (b in Boxes.find(detOut, DET_SIDE, DET_SIDE)) {
                stats.rawBoxes++
                // Back to the picture's pixels.
                val l = ((b.left + tx) / scale).toInt().coerceIn(0, width - 1)
                val t = ((b.top + ty) / scale).toInt().coerceIn(0, height - 1)
                val r = ceil((b.right + tx) / scale).toInt().coerceIn(l + 1, width)
                val bt = ceil((b.bottom + ty) / scale).toInt().coerceIn(t + 1, height)
                boxes += Box(l, t, r, bt, b.score)
            }
        }
        val lines = ArrayList<TextLine>()
        val merged = Boxes.order(Boxes.merge(boxes))
        stats.boxes = merged.size
        for (box in merged) {
            if (lines.size >= maxLines || System.nanoTime() > deadlineNanos) {
                stats.stoppedEarly = stats.stoppedEarly || lines.size < maxLines
                break
            }
            val read = readBox(image, box) ?: continue
            lines += read
        }
        lastStats = stats
        return lines
    }

    private fun readBox(image: Image, box: Box): TextLine? {
        val w = box.right - box.left
        val h = box.bottom - box.top
        if (w < 2 || h < 2) return null
        if (h >= w * 1.5f) {
            // Upright text (or one narrow glyph): read it turned a quarter to the left, as the models expect.
            val text = recognize(image, box.left.toFloat(), box.top.toFloat(), w.toFloat(), h.toFloat(), rotate = true)
                ?: return null
            return text.toLine(box)
        }
        val pieces = Splits.pieces(image, box, maxSourceWidth = floor(h * REC_WIDTH / REC_HEIGHT.toFloat() * 0.98f).toInt())
        val out = StringBuilder()
        var confidence = 0f
        var counted = 0
        for (p in pieces) {
            val r = recognize(image, p.start.toFloat(), box.top.toFloat(), (p.end - p.start).toFloat(), h.toFloat(), rotate = false)
                ?: continue
            if (out.isNotEmpty() && p.gapBefore && !out.endsWith(' ') && !r.text.startsWith(' ')) out.append(' ')
            out.append(r.text)
            confidence += r.confidence * r.text.length
            counted += r.text.length
        }
        val text = out.toString().replace(SPACES, " ").trim()
        if (text.isEmpty() || counted == 0) return null
        return Read(text, confidence / counted).toLine(box)
    }

    private fun Read.toLine(box: Box): TextLine? {
        val clean = text.replace(SPACES, " ").trim()
        if (clean.isEmpty() || confidence < MIN_CONFIDENCE) return null
        return TextLine(clean, box.left, box.top, box.right, box.bottom, confidence)
    }

    private class Read(val text: String, val confidence: Float)

    /** Reads the region ([x], [y], [w], [h]) of [image]; turned a quarter to the left first when [rotate]. */
    private fun recognize(image: Image, x: Float, y: Float, w: Float, h: Float, rotate: Boolean): Read? {
        val outW = if (rotate) h else w
        val outH = if (rotate) w else h
        val resizedW = min(REC_WIDTH, max(1, ceil(REC_HEIGHT * outW / outH).toInt()))
        recIn.fill(0f)
        val plane = REC_HEIGHT * REC_WIDTH
        for (row in 0 until REC_HEIGHT) {
            val v = (row + 0.5f) * outH / REC_HEIGHT - 0.5f
            for (col in 0 until resizedW) {
                val u = (col + 0.5f) * outW / resizedW - 0.5f
                // Rotated a quarter to the left: the output's (u, v) is the region's (w - 1 - v, u).
                val sx = if (rotate) x + (w - 1 - v) else x + u
                val sy = if (rotate) y + u else y + v
                val c = image.bilinear(sx, sy)
                val i = row * REC_WIDTH + col
                recIn[i] = ((c and 0xFF) - 127.5f) / 127.5f // blue first (BGR)
                recIn[plane + i] = ((c shr 8 and 0xFF) - 127.5f) / 127.5f
                recIn[2 * plane + i] = ((c shr 16 and 0xFF) - 127.5f) / 127.5f
            }
        }
        val t0 = System.nanoTime()
        models.recognize(recIn, recOut)
        stats.recognizeMs += (System.nanoTime() - t0) / 1_000_000
        stats.recognized++
        val (text, confidence) = Ctc.decode(recOut, REC_STEPS, vocabulary)
        if (stats.texts.size < 20) stats.texts += "$text:${(confidence * 100).roundToInt()}"
        return if (text.isEmpty()) null else Read(text, confidence)
    }

    /** Fills the detector's input with the square at ([tx], [ty]); false when the square is one flat colour. */
    private fun fillDetector(image: Image, scale: Float, tx: Int, ty: Int): Boolean {
        val plane = DET_SIDE * DET_SIDE
        var lo = Int.MAX_VALUE
        var hi = Int.MIN_VALUE
        for (y in 0 until DET_SIDE) {
            val sy = (ty + y + 0.5f) / scale - 0.5f
            for (x in 0 until DET_SIDE) {
                val i = y * DET_SIDE + x
                val sx = (tx + x + 0.5f) / scale - 0.5f
                if (sy > image.height - 0.5f || sx > image.width - 0.5f) {
                    // Past the picture's edge (a short last square): the normalized mean, i.e. zero.
                    detIn[i] = 0f
                    detIn[plane + i] = 0f
                    detIn[2 * plane + i] = 0f
                    continue
                }
                val c = image.area(sx, sy, 1f / scale)
                val luma = (c shr 16 and 0xFF) * 299 + (c shr 8 and 0xFF) * 587 + (c and 0xFF) * 114
                if (luma < lo) lo = luma
                if (luma > hi) hi = luma
                // Channels written in reverse (BGR), each normalized with its own RGB mean and deviation.
                detIn[i] = ((c and 0xFF) - MEAN[2]) / STD[2]
                detIn[plane + i] = ((c shr 8 and 0xFF) - MEAN[1]) / STD[1]
                detIn[2 * plane + i] = ((c shr 16 and 0xFF) - MEAN[0]) / STD[0]
            }
        }
        // Brightness spread in thousandths of a level: text, even faint, differs from its background by more.
        return hi - lo > FLAT_SPREAD
    }

    internal class Image(val argb: IntArray, val width: Int, val height: Int) {
        fun at(x: Int, y: Int): Int = argb[y.coerceIn(0, height - 1) * width + x.coerceIn(0, width - 1)]

        fun luma(x: Int, y: Int): Int {
            val c = at(x, y)
            return ((c shr 16 and 0xFF) * 299 + (c shr 8 and 0xFF) * 587 + (c and 0xFF) * 114) / 1000
        }

        /** Bilinear sample at (x, y) in pixel-center coordinates, as packed RGB. */
        fun bilinear(x: Float, y: Float): Int {
            val x0 = floor(x).toInt()
            val y0 = floor(y).toInt()
            val fx = x - x0
            val fy = y - y0
            val a = at(x0, y0)
            val b = at(x0 + 1, y0)
            val c = at(x0, y0 + 1)
            val d = at(x0 + 1, y0 + 1)
            fun ch(shift: Int): Int {
                val top = (a shr shift and 0xFF) * (1 - fx) + (b shr shift and 0xFF) * fx
                val bottom = (c shr shift and 0xFF) * (1 - fx) + (d shr shift and 0xFF) * fx
                return (top * (1 - fy) + bottom * fy).roundToInt().coerceIn(0, 255)
            }
            return (ch(16) shl 16) or (ch(8) shl 8) or ch(0)
        }

        /** The average over a [step]-wide square around (x, y) when shrinking by more than 1.5, else bilinear. */
        fun area(x: Float, y: Float, step: Float): Int {
            if (step < 1.5f) return bilinear(x, y)
            val half = step / 2
            val x0 = floor(x - half + 0.5f).toInt()
            val x1 = max(x0, ceil(x + half - 0.5f).toInt())
            val y0 = floor(y - half + 0.5f).toInt()
            val y1 = max(y0, ceil(y + half - 0.5f).toInt())
            var r = 0
            var g = 0
            var b = 0
            var n = 0
            for (yy in y0..y1) for (xx in x0..x1) {
                val c = at(xx, yy)
                r += c shr 16 and 0xFF
                g += c shr 8 and 0xFF
                b += c and 0xFF
                n++
            }
            return ((r / n) shl 16) or ((g / n) shl 8) or (b / n)
        }
    }

    internal data class Box(val left: Int, val top: Int, val right: Int, val bottom: Int, val score: Float)

    companion object {
        const val MAX_LINES = 120
        private const val MIN_CONFIDENCE = 0.5f
        private const val OVERLAP = 96
        /** A square whose brightness varies by no more than this (8 of 255 levels, x 1000) holds no text. */
        private const val FLAT_SPREAD = 8_000
        private val SPACES = Regex("\\s+")
        private val MEAN = floatArrayOf(0.406f * 255f, 0.456f * 255f, 0.485f * 255f)
        private val STD = floatArrayOf(0.225f * 255f, 0.224f * 255f, 0.229f * 255f)

        /** Start offsets of the overlapping squares that cover [length] scaled pixels. */
        internal fun tileStarts(length: Int): List<Int> {
            if (length <= DET_SIDE) return listOf(0)
            val step = DET_SIDE - OVERLAP
            val n = ceil((length - OVERLAP).toFloat() / step).toInt()
            return List(n) { i -> ((length - DET_SIDE).toLong() * i / (n - 1)).toInt() }
        }
    }
}

/** Finding and ordering text boxes in the detector's probability map. */
internal object Boxes {
    private const val THRESHOLD = 0.2f
    private const val BOX_SCORE = 0.45f
    private const val UNCLIP = 1.4f
    private const val MIN_SIDE = 3
    private const val MAX_CANDIDATES = 3000

    /** Upright boxes around the connected regions above [THRESHOLD], grown as the models' training expects. */
    fun find(prob: FloatArray, width: Int, height: Int): List<TextReader.Box> {
        val seen = BooleanArray(width * height)
        val stack = IntArray(width * height)
        val out = ArrayList<TextReader.Box>()
        for (start in 0 until width * height) {
            if (seen[start] || prob[start] <= THRESHOLD) continue
            var l = width
            var t = height
            var r = -1
            var b = -1
            var top = 0
            stack[top++] = start
            seen[start] = true
            while (top > 0) {
                val p = stack[--top]
                val x = p % width
                val y = p / width
                if (x < l) l = x
                if (x > r) r = x
                if (y < t) t = y
                if (y > b) b = y
                if (x > 0) push(p - 1, prob, seen, stack, top)?.let { top = it }
                if (x < width - 1) push(p + 1, prob, seen, stack, top)?.let { top = it }
                if (y > 0) push(p - width, prob, seen, stack, top)?.let { top = it }
                if (y < height - 1) push(p + width, prob, seen, stack, top)?.let { top = it }
            }
            val w = r - l + 1
            val h = b - t + 1
            if (min(w, h) < MIN_SIDE) continue
            var sum = 0f
            for (yy in t..b) for (xx in l..r) sum += prob[yy * width + xx]
            val score = sum / (w * h)
            if (score < BOX_SCORE) continue
            // Unclip: grow each side by area x ratio / perimeter (the detector marks a shrunk core of the text).
            val d = w * h * UNCLIP / (2f * (w + h))
            val gl = max(0f, l - d)
            val gt = max(0f, t - d)
            val gr = min(width.toFloat(), r + 1 + d)
            val gb = min(height.toFloat(), b + 1 + d)
            if (min(gr - gl, gb - gt) < MIN_SIDE + 2) continue
            out += TextReader.Box(gl.toInt(), gt.toInt(), ceil(gr).toInt(), ceil(gb).toInt(), score)
            if (out.size >= MAX_CANDIDATES) break
        }
        return out
    }

    private fun push(p: Int, prob: FloatArray, seen: BooleanArray, stack: IntArray, top: Int): Int? {
        if (seen[p] || prob[p] <= THRESHOLD) return null
        seen[p] = true
        stack[top] = p
        return top + 1
    }

    /**
     * Joins boxes found twice where squares overlap, and halves of a line cut at a square's edge: boxes that overlap
     * and share most of their height become one.
     */
    fun merge(boxes: List<TextReader.Box>): List<TextReader.Box> {
        // Each box takes in every later box it overlaps, again until nothing more joins, so one pass over the list
        // does it (instead of starting over after every join, which is slow on a busy picture).
        val list = boxes.toMutableList()
        var i = 0
        while (i < list.size) {
            var a = list[i]
            var grew = true
            while (grew) {
                grew = false
                var j = i + 1
                while (j < list.size) {
                    val b = list[j]
                    if (sameLine(a, b)) {
                        a = TextReader.Box(min(a.left, b.left), min(a.top, b.top), max(a.right, b.right), max(a.bottom, b.bottom), max(a.score, b.score))
                        list.removeAt(j)
                        grew = true
                    } else {
                        j++
                    }
                }
            }
            list[i] = a
            i++
        }
        return list
    }

    private fun sameLine(a: TextReader.Box, b: TextReader.Box): Boolean {
        val xOverlap = min(a.right, b.right) - max(a.left, b.left)
        if (xOverlap <= 0) return false
        val yOverlap = min(a.bottom, b.bottom) - max(a.top, b.top)
        val minH = min(a.bottom - a.top, b.bottom - b.top)
        return yOverlap > 0.5f * minH
    }

    /** Top to bottom; boxes whose tops are within half a line of each other count as one row, read left to right. */
    fun order(boxes: List<TextReader.Box>): List<TextReader.Box> {
        val sorted = boxes.sortedWith(compareBy({ it.top }, { it.left })).toMutableList()
        for (i in 1 until sorted.size) {
            var j = i
            while (j > 0) {
                val a = sorted[j - 1]
                val b = sorted[j]
                val tol = max(10, min(a.bottom - a.top, b.bottom - b.top) / 2)
                if (abs(b.top - a.top) < tol && b.left < a.left) {
                    sorted[j - 1] = b
                    sorted[j] = a
                    j--
                } else {
                    break
                }
            }
        }
        return sorted
    }
}

/** Cutting a line wider than the recognizer takes into pieces, at gaps between words where it can. */
internal object Splits {
    data class Piece(val start: Int, val end: Int, val gapBefore: Boolean)

    fun pieces(image: TextReader.Image, box: TextReader.Box, maxSourceWidth: Int): List<Piece> {
        val w = box.right - box.left
        if (maxSourceWidth <= 0 || w <= maxSourceWidth) return listOf(Piece(box.left, box.right, false))
        val ink = inkPerColumn(image, box)
        val out = ArrayList<Piece>()
        var start = box.left
        var gap = false
        while (start < box.right) {
            val end = start + maxSourceWidth
            if (end >= box.right) {
                out += Piece(start, box.right, gap)
                break
            }
            // The emptiest column in the last fifth of this piece; the rightmost of equals.
            val from = max(start + 1, end - maxSourceWidth / 5)
            var best = end
            var bestInk = Int.MAX_VALUE
            for (x in from..end) {
                val v = ink[x - box.left]
                if (v <= bestInk) {
                    bestInk = v
                    best = x
                }
            }
            out += Piece(start, best, gap)
            gap = bestInk == 0
            start = best
        }
        return out
    }

    /** How many pixels in each column differ clearly from the line's background (its most common brightness). */
    fun inkPerColumn(image: TextReader.Image, box: TextReader.Box): IntArray {
        val hist = IntArray(256)
        for (y in box.top until box.bottom) for (x in box.left until box.right) hist[image.luma(x, y)]++
        val background = hist.indices.maxByOrNull { hist[it] } ?: 255
        return IntArray(box.right - box.left) { i ->
            var n = 0
            for (y in box.top until box.bottom) if (abs(image.luma(box.left + i, y) - background) > 40) n++
            n
        }
    }
}

/** Greedy CTC decoding of the recognizer's per-step probabilities. */
internal object Ctc {
    /** The text and the mean probability of its characters; blank is index 0. */
    fun decode(probs: FloatArray, steps: Int, vocabulary: List<String>): Pair<String, Float> {
        val n = vocabulary.size
        val sb = StringBuilder()
        var previous = -1
        var sum = 0f
        var count = 0
        for (t in 0 until steps) {
            val off = t * n
            var best = 0
            var bestP = probs[off]
            for (c in 1 until n) {
                val p = probs[off + c]
                if (p > bestP) {
                    bestP = p
                    best = c
                }
            }
            if (best != 0 && best != previous) {
                sb.append(vocabulary[best])
                sum += bestP
                count++
            }
            previous = best
        }
        return sb.toString() to if (count == 0) 0f else sum / count
    }
}
