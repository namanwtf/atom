package atom.device.tools

import atom.device.screen.VisibleNode

/**
 * The contacts app's new-contact form, as add_contact finishes it: the Save button to tap, and whether the form is
 * still on screen afterwards. Plain data in, so it is tested without a phone.
 */
internal object ContactForm {
    private val SAVE = setOf("save", "done", "✓", "speichern", "enregistrer", "guardar", "salva", "salvar", "सहेजें")

    /** The Save button among [nodes]: an enabled element whose text or description is a save word, highest on screen. */
    fun saveButton(nodes: List<VisibleNode>): Int? = nodes.indices
        .filter { i ->
            val n = nodes[i]
            n.enabled && !n.editable && listOf(n.text, n.description).any { it?.trim()?.lowercase() in SAVE }
        }
        .minByOrNull { nodes[it].box.top }

    /** True while the form is still open: a Save button and a field holding the [name] being added. */
    fun stillOpen(nodes: List<VisibleNode>, name: String): Boolean =
        saveButton(nodes) != null && nodes.any { it.editable && it.text?.contains(name, ignoreCase = true) == true }
}
