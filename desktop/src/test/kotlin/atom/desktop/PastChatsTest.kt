package atom.desktop

import atom.core.io.deleteTreeNoFollow
import java.io.File
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PastChatsTest {
    private val home: File = Files.createTempDirectory("atom-chats-test").toFile()

    @AfterTest
    fun cleanUp() {
        home.deleteTreeNoFollow()
    }

    private fun chat(vararg said: String) = said.flatMap { listOf(ChatLog.Entry("You", it), ChatLog.Entry("Atom", "ok: $it")) }

    @Test
    fun chatsAreKeptNewestFirstAndCanBeTakenBackOrDeleted() {
        assertNull(PastChats.keep(home, listOf(ChatLog.Entry("Note", "Now using OpenAI."))), "nothing the user said: nothing kept")
        val a = assertNotNull(PastChats.keep(home, chat("How much battery?"), now = 1))
        val b = assertNotNull(PastChats.keep(home, chat("Find my big files", "and the oldest?"), now = 2))
        assertEquals(listOf(b.id, a.id), PastChats.all(home).map { it.id })
        assertEquals("Find my big files", b.title)

        val back = assertNotNull(PastChats.take(home, a.id))
        assertEquals(chat("How much battery?"), back.lines)
        assertEquals(listOf(b.id), PastChats.all(home).map { it.id })
        assertNull(PastChats.take(home, a.id))

        PastChats.delete(home, b.id)
        assertTrue(PastChats.all(home).isEmpty())
    }

    @Test
    fun onlyTheNewestAreKeptAndLongTitlesAreCutAtAWord() {
        repeat(PastChats.MAX + 5) { PastChats.keep(home, chat("chat $it"), now = it.toLong()) }
        val all = PastChats.all(home)
        assertEquals(PastChats.MAX, all.size)
        assertEquals("chat ${PastChats.MAX + 4}", all.first().title)
        val title = PastChats.title(chat("Please find every photo from the trip to the sea last summer and put them in one folder"))
        assertTrue(title.endsWith("…") && title.length <= 60 && !title.dropLast(1).endsWith(" "), title)
        assertEquals("Chat", PastChats.title(listOf(ChatLog.Entry("You", "   "))))
    }

    @Test
    fun searchLooksAtTitlesAndWhatWasSaid() {
        val a = assertNotNull(PastChats.keep(home, chat("How much battery?")))
        val b = assertNotNull(PastChats.keep(home, chat("Find my big files")))
        val all = PastChats.all(home)
        assertEquals(all, PastChats.search(all, ""))
        assertEquals(listOf(a.id), PastChats.search(all, "BATTERY").map { it.id })
        assertEquals(listOf(b.id), PastChats.search(all, "ok: find").map { it.id })
    }
}
