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

    /**
     * True while the form is still open: a Save button and the [name] being added in its fields, whole in one field or
     * split over several (a first name field and a last name field).
     */
    fun stillOpen(nodes: List<VisibleNode>, name: String): Boolean {
        if (saveButton(nodes) == null) return false
        val fields = nodes.filter { it.editable }.mapNotNull { it.text?.lowercase() }
        if (fields.any { it.contains(name.lowercase()) }) return true
        val words = name.lowercase().split(Regex("\\s+")).filter { it.isNotEmpty() }
        return words.isNotEmpty() && words.all { w -> fields.any { f -> w in f.split(Regex("\\s+")) } }
    }
}
