package atom.device.screen

import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Benchmark task b18, run 52805389340: asked to delete Old ideas, the model tapped Delete on 'General note'. */
class WrongItemTest {
    private val dialog = listOf("\"Are you sure you want to delete note 'General note'?\"", "Button \"Cancel\"", "Button \"Delete\"")

    @BeforeTest fun fresh() = WrongItem.reset()

    @Test fun theB18DeleteIsTurnedBackOnceThenAsks() {
        val note = WrongItem.refusal(dialog, "Delete my note called Old ideas.")
        assertNotNull(note)
        assertTrue(note.contains("\"General note\"") && note.contains("Cancel"))
        assertNull(WrongItem.refusal(dialog, "Delete my note called Old ideas."), "the same tap again goes on to the approval")
        WrongItem.reset()
        assertNotNull(WrongItem.refusal(dialog, "Delete my note called Old ideas."), "a new task starts afresh")
    }

    @Test fun theRightItemIsNotTurnedBack() {
        val right = listOf("\"Are you sure you want to delete note 'Old ideas'?\"", "Button \"Delete\"")
        assertNull(WrongItem.refusal(right, "Delete my note called Old ideas."))
        assertNull(WrongItem.refusal(right, "please delete the old ideas note"), "case and word order around it do not matter")
        assertNull(WrongItem.refusal(listOf("Delete “beach.png”?"), "Delete the beach photo from my Holiday album"), "a file name without its extension")
    }

    @Test fun requestsThatPointWithoutNamingAreNotTurnedBack() {
        for (words in listOf("Delete this note", "delete all my notes", "Delete the last photo I took", "remove it")) {
            assertNull(WrongItem.refusal(dialog, words), words)
        }
    }

    @Test fun nothingToCompare() {
        assertNull(WrongItem.refusal(listOf("Delete 1 item?", "Button \"Delete\""), "Delete my note called Old ideas"), "no name in quotes")
        assertNull(WrongItem.refusal(listOf("Button \"Delete\" desc=\"Remove item\""), "Delete the note Old ideas"), "attributes are not names")
        assertNull(WrongItem.refusal(dialog, null), "outside a task")
        assertEquals("General note", WrongItem.named(dialog))
        assertEquals("Holiday 2025", WrongItem.named(listOf("Remove album \"Holiday 2025\" from the list?")))
    }
}
