package atom.device.screen

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Benchmark task b16, run 52805389340: "oranges" typed over "apples, milk" without append, and nothing said so. */
class TypingTest {
    @Test fun replacingTextSaysWhatWasThere() {
        val note = Typing.replacedNote("apples, milk", "oranges", append = false)
        assertTrue(note.contains("\"apples, milk\"") && note.contains("append=true"), note)
    }

    @Test fun nothingLost() {
        assertEquals("", Typing.replacedNote("", "oranges", append = false), "an empty field")
        assertEquals("", Typing.replacedNote("  ", "oranges", append = false), "only spaces")
        assertEquals("", Typing.replacedNote("apples, milk", "oranges", append = true), "appended")
        assertEquals("", Typing.replacedNote("apples, milk", "apples, milk\noranges", append = false), "the old text kept")
    }

    @Test fun longTextIsShortened() {
        val note = Typing.replacedNote("x".repeat(500), "y", append = false)
        assertTrue(note.contains("x".repeat(200) + "…") && !note.contains("x".repeat(201)))
    }
}
