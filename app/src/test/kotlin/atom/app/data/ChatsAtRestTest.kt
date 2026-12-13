package atom.app.data

import atom.core.io.AtRest
import atom.core.io.deleteTreeNoFollow
import atom.core.llm.ChatMessage
import java.io.File
import java.nio.file.Files
import javax.crypto.KeyGenerator
import kotlinx.coroutines.runBlocking
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Chats and the run journal are sealed at rest; a missing key never lets a blank chat replace a saved one. */
class ChatsAtRestTest {
    private val dir: File = Files.createTempDirectory("atom-chats").toFile()
    private val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()

    @AfterTest
    fun cleanUp() {
        AtRest.uninstall()
        dir.deleteTreeNoFollow()
    }

    private val id = "c" + "0".repeat(31)

    private fun chat(vararg texts: String) = Conversation(
        id = id, title = "Dinner", createdAt = 1, updatedAt = 2,
        messages = texts.map { StoredMessage(ChatMessage.user(it)) },
    )

    @Test
    fun aChatThatCannotBeOpenedYetIsNeverReplacedByABlankOne(): Unit = runBlocking {
        AtRest.install { key }
        val chats = File(dir, "chats")
        ConversationStore(chats).save(chat("Book a table for Priya"))
        val file = chats.listFiles()!!.first { it.name.startsWith(id) }
        val before = file.readBytes()

        AtRest.install { null }
        val store = ConversationStore(chats)
        assertNull(store.load(id))
        assertTrue(store.isUnreadable(id))
        assertFailsWith<AtRest.KeyUnavailable> { store.save(chat()) }
        assertContentEquals(before, file.readBytes(), "the saved chat is left exactly as it was")

        AtRest.install { key }
        assertEquals("Book a table for Priya", ConversationStore(chats).load(id)?.messages?.single()?.message?.text)
    }

    @Test
    fun deletingAChatAlsoDeletesCopiesSetAside(): Unit = runBlocking {
        val chats = File(dir, "chats").apply { mkdirs() }
        val store = ConversationStore(chats)
        store.save(chat("hello"))
        File(chats, "$id.json.unreadable").writeText("an old damaged copy")
        store.delete(id)
        assertFalse(chats.listFiles()!!.any { it.name.startsWith(id) }, "nothing of the chat is left")
    }

    @Test
    fun theRunJournalIsNotReadableOnDiskAndStillReplays(): Unit = runBlocking {
        AtRest.install { key }
        val journal = RunJournal(File(dir, "journal"))
        journal.begin(id, 0)
        journal.append(id, StoredMessage(ChatMessage.user("Text Priya I'm running late")))
        val raw = File(dir, "journal").listFiles()!!.single().readText()
        assertFalse("Priya" in raw)
        val replayed = journal.replay(id, chat())
        assertEquals("Text Priya I'm running late", replayed?.messages?.single()?.message?.text)

        AtRest.install { null }
        assertFailsWith<AtRest.KeyUnavailable> { journal.replay(id, chat()) }
        assertEquals(listOf(id), journal.pending(), "kept for the next start")
    }
}
