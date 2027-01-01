package atom.desktop

import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.PosixFilePermissions

/**
 * Earlier chats of the computer window, kept in ATOM's folder (readable only by this user) as on the phone's chat
 * list: "New chat" puts the chat here instead of deleting it, and one can be opened again to carry on or deleted.
 * Holds the [MAX] newest; the chat open now stays in [ChatLog].
 */
object PastChats {
    private const val FILE = "past-chats.json"
    const val MAX = 50
    private const val TITLE_CHARS = 60

    @Serializable
    data class Chat(val id: String, val title: String, val at: Long, val lines: List<ChatLog.Entry>)

    private val json = Json { ignoreUnknownKeys = true }
    private val serializer = ListSerializer(Chat.serializer())

    /** Newest first. */
    fun all(home: File): List<Chat> = runCatching { json.decodeFromString(serializer, File(home, FILE).readText()) }.getOrDefault(emptyList())

    /** Keeps [lines] as a past chat; null when there is nothing the user said in it. */
    @Synchronized
    fun keep(home: File, lines: List<ChatLog.Entry>, now: Long = System.currentTimeMillis()): Chat? {
        if (lines.none { it.who == "You" }) return null
        val chat = Chat(java.util.UUID.randomUUID().toString().take(12), title(lines), now, lines.takeLast(ChatLog.MAX))
        save(home, (listOf(chat) + all(home)).take(MAX))
        return chat
    }

    /** Takes the chat [id] out of the list, to open it again; null when it is gone. */
    @Synchronized
    fun take(home: File, id: String): Chat? {
        val list = all(home)
        val chat = list.firstOrNull { it.id == id } ?: return null
        save(home, list - chat)
        return chat
    }

    @Synchronized
    fun delete(home: File, id: String) = save(home, all(home).filter { it.id != id })

    @Synchronized
    fun clear(home: File) {
        File(home, FILE).delete()
    }

    /** What the chat was about: the user's first message, cut at a word. */
    fun title(lines: List<ChatLog.Entry>): String {
        val first = lines.firstOrNull { it.who == "You" }?.text?.replace(Regex("\\s+"), " ")?.trim().orEmpty()
        if (first.length <= TITLE_CHARS) return first.ifEmpty { "Chat" }
        val head = first.take(TITLE_CHARS - 1)
        val at = head.lastIndexOf(' ').takeIf { it > TITLE_CHARS / 2 } ?: head.length
        return head.take(at).trimEnd() + "…"
    }

    /** The chats whose title or words contain [query] (all for a blank one). */
    fun search(chats: List<Chat>, query: String): List<Chat> {
        val q = query.trim().lowercase()
        if (q.isEmpty()) return chats
        return chats.filter { c -> c.title.lowercase().contains(q) || c.lines.any { it.who != "Step" && it.text.lowercase().contains(q) } }
    }

    private fun save(home: File, chats: List<Chat>) {
        runCatching {
            home.mkdirs()
            val tmp = File(home, "$FILE.tmp")
            tmp.writeText("")
            runCatching { Files.setPosixFilePermissions(tmp.toPath(), PosixFilePermissions.fromString("rw-------")) }
            tmp.writeText(json.encodeToString(serializer, chats))
            Files.move(tmp.toPath(), File(home, FILE).toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        }
    }
}
