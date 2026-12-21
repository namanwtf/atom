package atom.device.tools

import atom.device.screen.Box
import atom.device.screen.VisibleNode
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ContactFormTest {
    private fun node(text: String? = null, desc: String? = null, top: Int = 0, editable: Boolean = false, enabled: Boolean = true) =
        VisibleNode(null, text, desc, true, editable, enabled, Box(0, top, 200, top + 100))

    private val form = listOf(
        node("Cancel", top = 100),
        node("Save", top = 100),
        node("Ravi Kumar", top = 400, editable = true),
        node("9876543210", top = 600, editable = true),
        node("Save to", top = 900),
    )

    @Test
    fun theFormsSaveButtonIsFoundByItsWord() {
        assertEquals(1, ContactForm.saveButton(form))
        assertEquals(0, ContactForm.saveButton(listOf(node(desc = "Done", top = 50))))
        assertNull(ContactForm.saveButton(listOf(node("Save", enabled = false), node("Save", editable = true))))
        assertNull(ContactForm.saveButton(listOf(node("Save to"), node("Saved contacts"))), "only the word itself")
    }

    @Test
    fun theFormCountsAsOpenWhileItHoldsTheNameAndASaveButton() {
        assertTrue(ContactForm.stillOpen(form, "Ravi Kumar"))
        assertFalse(ContactForm.stillOpen(listOf(node("Ravi Kumar", top = 300), node("9876543210")), "Ravi Kumar"), "the saved contact's page")
        assertFalse(ContactForm.stillOpen(form, "Sam"), "a form for someone else")
        // Google Contacts splits the name into a first name and a last name field.
        val split = listOf(node("Save", top = 1236), node("Ravi", top = 1493, editable = true), node("Kumar", top = 1650, editable = true))
        assertTrue(ContactForm.stillOpen(split, "Ravi Kumar"))
        assertFalse(ContactForm.stillOpen(split.take(2), "Ravi Kumar"), "only half the name is there")
    }
}
