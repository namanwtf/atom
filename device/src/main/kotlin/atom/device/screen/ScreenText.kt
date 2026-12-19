package atom.device.screen

import android.graphics.Bitmap
import atom.core.ocr.TextLine

/**
 * Reading the text in the screen's picture on the phone, for screens whose outline misses it: games, pictures,
 * maps, canvases and apps that draw their own text. The app provides the reader once its models are installed
 * ([reader]); read_screen adds what it reads ([section]).
 */
object ScreenText {
    fun interface Reader {
        /** The lines in [bitmap], or null when the reader is not ready. Runs off the main thread. */
        suspend fun read(bitmap: Bitmap): List<TextLine>?

        /** True when the last [read] hit its time limit, so part of the picture was not read. */
        fun lastReadStoppedEarly(): Boolean = false
    }

    /** Set by the app while the text-reading models are installed and switched on; null otherwise. */
    @Volatile
    var reader: Reader? = null

    /** An outline with fewer labels than this, or less text, gets the picture's text added. */
    private const val FEW_LABELS = 4
    private const val LITTLE_TEXT = 60

    /** True when the latest outline ([labels]) says little: the picture probably holds text it misses. */
    fun outlineIsSparse(labels: Collection<String>): Boolean =
        labels.count { it.isNotBlank() } < FEW_LABELS || labels.sumOf { it.length } < LITTLE_TEXT

    /**
     * The lines not already in the outline ([labels]), as a section for read_screen; null when there are none.
     * Tap by x,y: each line's centre.
     */
    fun section(lines: List<TextLine>, labels: Collection<String>, limitChars: Int = 3_000): String? {
        val known = labels.map(::norm).filter { it.isNotEmpty() }
        val fresh = lines.filter { line ->
            val n = norm(line.text)
            n.isNotEmpty() && known.none { it.contains(n) }
        }
        if (fresh.isEmpty()) return null
        return buildString {
            append("Text read from the screen's picture on the phone (not in the outline above; tap by x,y):")
            for (l in fresh) {
                val row = "\n- \"${l.text}\" (${l.centerX},${l.centerY})"
                if (length + row.length > limitChars) {
                    append("\n- …")
                    break
                }
                append(row)
            }
        }
    }

    private fun norm(s: String) = s.lowercase().filter { it.isLetterOrDigit() }
}
