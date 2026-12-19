package atom.core.ocr

import atom.core.ondevice.TextModels
import atom.core.ondevice.TextShapes.DET_SIDE
import atom.core.ondevice.TextShapes.REC_STEPS
import atom.core.ondevice.TextShapes.VOCABULARY
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class TextReaderTest {

    private val vocabulary = List(VOCABULARY) { i ->
        when (i) {
            0 -> "blank"
            VOCABULARY - 1 -> " "
            else -> ('A' + (i - 1) % 26).toString()
        }
    }

    /** Index of [ch] in the test vocabulary. */
    private fun id(ch: Char) = if (ch == ' ') VOCABULARY - 1 else ch - 'A' + 1

    private fun steps(vararg ids: Int): FloatArray {
        val p = FloatArray(REC_STEPS * VOCABULARY)
        for (t in 0 until REC_STEPS) p[t * VOCABULARY + (ids.getOrNull(t) ?: 0)] = 0.9f
        return p
    }

    @Test
    fun ctcCollapsesRepeatsAndDropsBlanks() {
        val (text, confidence) = Ctc.decode(steps(id('H'), id('H'), 0, id('I'), 0, id('I'), id(' '), id('A')), REC_STEPS, vocabulary)
        assertEquals("HII A", text)
        assertTrue(abs(confidence - 0.9f) < 1e-6f)
        assertEquals("", Ctc.decode(steps(), REC_STEPS, vocabulary).first)
    }

    @Test
    fun squaresCoverAPhoneScreenWithOverlap() {
        assertEquals(listOf(0), TextReader.tileStarts(640))
        assertEquals(listOf(0, 391, 782), TextReader.tileStarts(1422))
        val starts = TextReader.tileStarts(2000)
        assertEquals(2000 - DET_SIDE, starts.last())
        assertTrue(starts.zipWithNext().all { (a, b) -> b - a <= DET_SIDE - 96 })
    }

    @Test
    fun boxesAreFoundAndGrownLikeTheModelsExpect() {
        val prob = FloatArray(DET_SIDE * DET_SIDE)
        for (y in 50 until 60) for (x in 100 until 200) prob[y * DET_SIDE + x] = 0.9f
        // A faint smudge (below the box score) and a dot (too small) are not text.
        for (y in 300 until 320) for (x in 300 until 340) prob[y * DET_SIDE + x] = 0.3f
        prob[500 * DET_SIDE + 500] = 0.9f
        val boxes = Boxes.find(prob, DET_SIDE, DET_SIDE)
        assertEquals(1, boxes.size, "$boxes")
        val b = boxes.single()
        // Grown by 100 x 10 x 1.4 / 220 = 6.4 on each side.
        assertEquals(listOf(93, 43, 207, 67), listOf(b.left, b.top, b.right, b.bottom))
    }

    @Test
    fun duplicatesFromOverlappingSquaresBecomeOneLineAndRowsReadLeftToRight() {
        val merged = Boxes.merge(
            listOf(
                TextReader.Box(10, 100, 300, 130, 0.9f),
                TextReader.Box(250, 102, 600, 131, 0.8f), // the same line, cut at a square's edge
                TextReader.Box(10, 200, 100, 230, 0.9f), // the next line
            ),
        )
        assertEquals(2, merged.size)
        assertEquals(TextReader.Box(10, 100, 600, 131, 0.9f), merged.first { it.top == 100 })
        val ordered = Boxes.order(
            listOf(
                TextReader.Box(500, 104, 600, 130, 1f),
                TextReader.Box(10, 100, 100, 130, 1f),
                TextReader.Box(10, 200, 100, 230, 1f),
            ),
        )
        assertEquals(listOf(10, 500, 10), ordered.map { it.left })
    }

    @Test
    fun longLinesAreCutAtGapsBetweenWords() {
        val w = 1000
        val h = 40
        val argb = IntArray(w * h) { 0xFFFFFF }
        // Dark "words" with white gaps at 340..360 and 700..720.
        for (y in 10 until 30) for (x in 0 until w) {
            if (x !in 340 until 360 && x !in 700 until 720) argb[y * w + x] = 0x000000
        }
        val image = TextReader.Image(argb, w, h)
        val pieces = Splits.pieces(image, TextReader.Box(0, 0, w, h, 1f), maxSourceWidth = 400)
        assertEquals(listOf(0, 359, 719), pieces.map { it.start }, "$pieces")
        assertEquals(w, pieces.last().end)
        assertEquals(listOf(false, true, true), pieces.map { it.gapBefore })
    }

    /**
     * End to end with stand-in networks: the "detector" marks dark pixels as text, the "recognizer" reads "OK".
     * The line comes back where it is in the full-size screen, across the overlapping squares.
     */
    @Test
    fun aLineOnAPhoneScreenComesBackAtItsPlace() {
        val w = 1080
        val h = 2400
        val argb = IntArray(w * h) { 0xFFFFFF }
        // A dark line of "text" 60 px tall at y 1500..1560, x 200..700 (in the second and third squares).
        for (y in 1500 until 1560) for (x in 200 until 700) argb[y * w + x] = 0x000000
        var detections = 0
        var recognitions = 0
        val models = object : TextModels {
            override fun detect(input: FloatArray, out: FloatArray) {
                detections++
                val plane = DET_SIDE * DET_SIDE
                for (i in 0 until plane) {
                    // The red channel (third plane): dark pixels are far below the mean.
                    out[i] = if (input[2 * plane + i] < -1.5f) 0.95f else 0f
                }
            }

            override fun recognize(input: FloatArray, out: FloatArray) {
                recognitions++
                steps(id('O'), 0, id('K')).copyInto(out)
            }

            override fun close() {}
        }
        val reader = TextReader(models, vocabulary)
        val lines = reader.read(argb, w, h)
        // 640 x 1422 after scaling: three squares; the top one is plain white, so the detector skips it.
        assertEquals(2, detections)
        assertEquals(1, reader.lastStats.blankTiles)
        assertEquals(1, lines.size, "$lines")
        val line = lines.single()
        assertEquals("OK", line.text)
        assertEquals(1, recognitions)
        // The box holds the dark area, grown on each side (a real detector marks a shrunk core of the text).
        assertTrue(line.left in 140..200 && line.right in 700..760, "$line")
        assertTrue(line.top in 1440..1500 && line.bottom in 1560..1620, "$line")
        assertTrue(abs(line.centerY - 1530) < 10, "$line")
    }

    @Test
    fun theDeadlineStopsReadingEarly() {
        val models = object : TextModels {
            override fun detect(input: FloatArray, out: FloatArray) = error("must not run after the deadline")
            override fun recognize(input: FloatArray, out: FloatArray) = error("must not run after the deadline")
            override fun close() {}
        }
        val reader = TextReader(models, vocabulary)
        val lines = reader.read(IntArray(100 * 100), 100, 100, deadlineNanos = System.nanoTime() - 1)
        assertTrue(lines.isEmpty())
        assertTrue(reader.lastStats.stoppedEarly, "the stop is reported, so read_screen can say text may be missing")
        assertEquals(0, reader.lastStats.tiles)
    }

    @Test
    fun warmingUpRunsEachModelOnceOnABlankInput() {
        var detections = 0
        var recognitions = 0
        val models = object : TextModels {
            override fun detect(input: FloatArray, out: FloatArray) {
                detections++
                assertTrue(input.all { it == 0f })
            }
            override fun recognize(input: FloatArray, out: FloatArray) {
                recognitions++
                assertTrue(input.all { it == 0f })
            }
            override fun close() {}
        }
        val ms = TextReader(models, vocabulary).warmUp()
        assertEquals(1, detections)
        assertEquals(1, recognitions)
        assertTrue(ms >= 0)
    }
}
