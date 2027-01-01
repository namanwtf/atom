package atom.core.agent

/**
 * Whether the user named someone, as [Recipients] judges it, for modules that see who a message goes to in their own
 * way (the computer's Live mode reads it off the screen). Pure.
 */
object NamedPeople {
    /** True when a word of [recipient]'s name, or the tail of their number, is in [userWords]. */
    fun named(recipient: String, userWords: String): Boolean = Recipients.named(recipient, userWords)
}
