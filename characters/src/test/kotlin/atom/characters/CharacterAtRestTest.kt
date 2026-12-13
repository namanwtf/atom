package atom.characters

import atom.characters.data.CharacterStore
import atom.characters.model.Character
import atom.characters.model.ChatBinding
import atom.characters.model.Persona
import atom.core.io.AtRest
import atom.core.io.deleteTreeNoFollow
import java.io.File
import java.nio.file.Files
import javax.crypto.KeyGenerator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Character chats, persona and library are sealed at rest, and a missing key never empties them. */
class CharacterAtRestTest {
    private val dir = Files.createTempDirectory("atom-character-at-rest").toFile()
    private val root = File(dir, "characters")
    private val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()

    @AfterTest
    fun cleanUp() {
        AtRest.uninstall()
        dir.deleteTreeNoFollow()
    }

    private fun plain(file: File) = String(file.readBytes(), Charsets.ISO_8859_1)

    @Test
    fun personaChatsAndStoryAreNotReadableOnDisk() = runTest {
        AtRest.install { key }
        val store = CharacterStore(root, Dispatchers.Unconfined) { 1_000 }
        store.load()
        val mira = store.save(Character(id = "mira", name = "Mira", profile = "A cartographer."))
        store.setPersona(Persona("Asha", "Lives near the harbour"))
        store.bind(ChatBinding("chat-1", mira.id, snapshot = mira))
        assertTrue(store.setStoryMemory(mira.id, "Asha told Mira about the lighthouse"))
        assertFalse("harbour" in plain(File(root, "persona.json")))
        assertFalse("Mira" in plain(File(root, "chats.json")))
        assertFalse("cartographer" in plain(File(root, "characters.json")))

        val reopened = CharacterStore(root, Dispatchers.Unconfined)
        reopened.load()
        assertEquals("Asha", reopened.persona.value.name)
        assertEquals("Mira", reopened.bindings.value.getValue("chat-1").snapshot.name)
        assertEquals("Asha told Mira about the lighthouse", reopened.storyMemory(mira.id))
    }

    @Test
    fun aKeyMissingForAMomentNeverReplacesSavedData() = runTest {
        AtRest.install { key }
        val store = CharacterStore(root, Dispatchers.Unconfined) { 1_000 }
        store.load()
        val mira = store.save(Character(id = "mira", name = "Mira"))
        store.setPersona(Persona("Asha"))
        store.bind(ChatBinding("chat-1", mira.id, snapshot = mira))
        store.setStoryMemory(mira.id, "first visit")
        val files = listOf("characters.json", "persona.json", "chats.json").map { File(root, it) }
        val before = files.map { it.readBytes() }

        AtRest.install { null }
        val blocked = CharacterStore(root, Dispatchers.Unconfined) { 2_000 }
        blocked.load()
        blocked.save(Character(id = "new", name = "New"))
        blocked.setPersona(Persona("Someone else"))
        blocked.bind(ChatBinding("chat-2", "new", snapshot = Character(id = "new", name = "New")))
        assertFalse(blocked.appendStoryMemory(mira.id, "second visit"))
        files.zip(before).forEach { (f, b) -> assertContentEquals(b, f.readBytes(), "${f.name} was left exactly as it was") }

        AtRest.install { key }
        val back = CharacterStore(root, Dispatchers.Unconfined)
        back.load()
        assertEquals(listOf("mira"), back.characters.value.map { it.id }.filter { it == "mira" })
        assertEquals("Asha", back.persona.value.name)
        assertEquals(setOf("chat-1"), back.bindings.value.keys)
        assertEquals("first visit", back.storyMemory(mira.id))
    }
}
