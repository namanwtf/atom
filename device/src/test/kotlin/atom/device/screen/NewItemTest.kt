package atom.device.screen

import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Benchmark task wb, run 52809336683: asked for a new note called Kettle, the model typed into the General note. */
class NewItemTest {
    private val words = "Chrome has the Kettle Corner shop open. Save the price of the blue kettle in a new note called Kettle."
    private val generalNote = listOf(
        "desc=\"Search\"", "desc=\"Create a new note\"", "desc=\"More options\"", "\"General note\"", "hint=\"Insert text here\"",
    )
    private val typed = "Kettle\nBlue kettle price: ₹1,499"

    @BeforeTest fun fresh() = NewItem.reset()

    @Test fun theWbTypingIsTurnedBackOnceThenGoesAhead() {
        val note = NewItem.refusal(generalNote, words, typed)
        assertNotNull(note)
        assertTrue(note.contains("new note called \"Kettle\"") && note.contains("Create"))
        assertNull(NewItem.refusal(generalNote, words, typed), "the same typing again goes ahead")
        NewItem.reset()
        assertNotNull(NewItem.refusal(generalNote, words, typed), "a new task starts afresh")
    }

    @Test fun makingTheNewItemIsNotTurnedBack() {
        val dialog = listOf("\"New note\"", "hint=\"Title\"", "\"Create\"", "\"Cancel\"")
        assertNull(NewItem.refusal(dialog, words, "Kettle"), "typing the name into the new item's title box")
        assertNull(NewItem.refusal(dialog, "Add a new event called Dentist at 3 tomorrow", "Dentist"), "the name's start")
        val kettle = listOf("desc=\"Create a new note\"", "\"Kettle\"", "hint=\"Insert text here\"")
        assertNull(NewItem.refusal(kettle, words, "Blue kettle: ₹1,499"), "the screen shows the new item's name")
    }

    @Test fun nothingToCompare() {
        assertNull(NewItem.refusal(generalNote, "Add oranges to my Shopping note", typed), "no new item asked for by name")
        assertNull(NewItem.refusal(listOf("\"General note\"", "hint=\"Insert text here\""), words, typed), "no way to make one")
        assertNull(NewItem.refusal(generalNote, null, typed), "outside a task")
        assertNull(NewItem.refusal(generalNote, words, ""), "clearing a field")
    }

    @Test fun theNameIsReadFromTheRequest() {
        assertEquals("note" to "Kettle", NewItem.asked(words))
        assertEquals("list" to "Trip", NewItem.asked("make a new list named 'Trip' with passport and tickets"))
        assertEquals("note" to "Shopping list", NewItem.asked("Create a new note called Shopping list and add milk"))
        assertEquals("file" to "notes.txt", NewItem.asked("Save it to a new file titled notes.txt"))
        assertNull(NewItem.asked("open my note called Kettle"))
    }
}
