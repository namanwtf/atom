package atom.desktop

import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.PosixFilePermissions

/**
 * The chat in the computer window, kept in ATOM's folder (readable only by this user) so it is still there after the
 * app is closed, and so ATOM remembers what was said. Holds the last [MAX] lines; "New chat" empties it.
 */
object ChatLog {
    private const val FILE = "chat.json"
    const val MAX = 400

    /** How many earlier lines ATOM is reminded of when a chat starts again. */
    const val RECALL = 20

    @Serializable
    data class Entry(val who: String, val text: String)

    private val json = Json { ignoreUnknownKeys = true }
    private val serializer = ListSerializer(Entry.serializer())

    fun load(home: File): List<Entry> = runCatching { json.decodeFromString(serializer, File(home, FILE).readText()) }.getOrDefault(emptyList())

    fun save(home: File, entries: List<Entry>) {
        runCatching {
            home.mkdirs()
            val tmp = File(home, "$FILE.tmp")
            tmp.writeText("")
            runCatching { Files.setPosixFilePermissions(tmp.toPath(), PosixFilePermissions.fromString("rw-------")) }
            tmp.writeText(json.encodeToString(serializer, entries.takeLast(MAX)))
            Files.move(tmp.toPath(), File(home, FILE).toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        }
    }

    fun clear(home: File) {
        File(home, FILE).delete()
    }

    /** The last turns of the kept chat, for ATOM to pick up where it left off: (from the user, text). */
    fun earlier(home: File): List<Pair<Boolean, String>> = load(home)
        .filter { it.who == "You" || it.who == "Atom" }
        .takeLast(RECALL)
        .map { (it.who == "You") to it.text }
}
