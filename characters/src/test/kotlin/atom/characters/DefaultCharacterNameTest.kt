package atom.characters

import atom.characters.data.DefaultCharacter
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse

/** Lumen's card, shown on her detail screen and repeated in chat, writes ATOM in capitals (#43). */
class DefaultCharacterNameTest {
    @Test
    fun lumenSaysAtomInCapitals() {
        val c = DefaultCharacter.create(0)
        assertEquals("ATOM", c.creator)
        val shown = listOf(c.profile, c.greeting, c.personality, c.scenario, c.exampleDialogue, c.creatorNotes) + c.tags + c.alternateGreetings
        shown.forEach { assertFalse(Regex("""\bAtom\b""").containsMatchIn(it), it) }
    }
}
