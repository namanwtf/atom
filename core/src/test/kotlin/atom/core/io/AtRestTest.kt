package atom.core.io

import java.io.File
import java.nio.file.Files
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

class AtRestTest {
    private val dir: File = Files.createTempDirectory("atom-atrest").toFile()

    private fun newKey(): SecretKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()

    @AfterTest
    fun cleanUp() {
        AtRest.uninstall()
        dir.deleteTreeNoFollow()
    }

    @Test
    fun aSavedFileIsNotReadableAsTextOnDiskButReadsBack() {
        AtRest.install(newKey().let { k -> { k } })
        val file = File(dir, "chat.json")
        AtRest.writeTextAtomic(file, """{"title":"Dinner with Priya"}""")
        val raw = file.readBytes()
        assertTrue(AtRest.isSealed(raw))
        assertFalse(String(raw, Charsets.ISO_8859_1).contains("Priya"))
        assertEquals("""{"title":"Dinner with Priya"}""", AtRest.readText(file))
        assertFalse(File(dir, ".chat.json.tmp").exists())
    }

    @Test
    fun aFileFromBeforeEncryptionStillReadsAndIsSealedInPlace() {
        AtRest.install(newKey().let { k -> { k } })
        val file = File(dir, "MEMORY.md").apply { writeText("# Memory\n- likes tea\n") }
        assertEquals("# Memory\n- likes tea\n", AtRest.readText(file))
        assertTrue(AtRest.sealInPlace(file))
        assertTrue(AtRest.isSealed(file.readBytes()))
        assertEquals("# Memory\n- likes tea\n", AtRest.readText(file))
        assertFalse(AtRest.sealInPlace(file), "already sealed")
    }

    @Test
    fun withoutAKeyWritesStayPlainAndNothingIsLost() {
        val file = File(dir, "steps.json")
        AtRest.writeTextAtomic(file, "plain")
        assertEquals("plain", file.readText())
        assertFalse(AtRest.ready())
        assertFalse(AtRest.sealInPlace(file))
        // A key that is briefly unavailable is asked again next time.
        var key: SecretKey? = null
        AtRest.install { key }
        assertFalse(AtRest.ready())
        key = newKey()
        assertTrue(AtRest.ready())
        assertTrue(AtRest.sealInPlace(file))
        assertEquals("plain", AtRest.readText(file))
    }

    @Test
    fun anotherKeyCannotOpenItAndSaysSo() {
        AtRest.install(newKey().let { k -> { k } })
        val file = File(dir, "chat.json")
        AtRest.writeTextAtomic(file, "secret")
        AtRest.install(newKey().let { k -> { k } })
        assertFailsWith<AtRest.Unreadable> { AtRest.readText(file) }
        AtRest.uninstall()
        assertFailsWith<AtRest.Unreadable> { AtRest.readText(file) }
        AtRest.setAside(file)
        assertFalse(file.exists())
        assertTrue(File(dir, "chat.json.unreadable").isFile, "kept, not deleted")
    }

    @Test
    fun textValuesAreSealedAndOldValuesPassThrough() {
        AtRest.install(newKey().let { k -> { k } })
        val sealed = AtRest.sealText("Rahul: running late")
        assertNotEquals("Rahul: running late", sealed)
        assertTrue(AtRest.isSealedText(sealed))
        assertFalse(sealed.contains("Rahul"))
        assertEquals("Rahul: running late", AtRest.openText(sealed))
        assertEquals("written before", AtRest.openText("written before"))
        assertEquals("", AtRest.sealText(""))
        // Two seals of the same text differ (a fresh IV each time).
        assertNotEquals(sealed, AtRest.sealText("Rahul: running late"))
        AtRest.install(newKey().let { k -> { k } })
        assertEquals("?", AtRest.openTextOr(sealed, "?"))
    }

    @Test
    fun aDamagedFileIsUnreadableNotGarbage() {
        val key = newKey()
        AtRest.install { key }
        val file = File(dir, "chat.json")
        AtRest.writeTextAtomic(file, "hello there")
        val bytes = file.readBytes()
        bytes[bytes.size - 1] = (bytes[bytes.size - 1].toInt() xor 1).toByte()
        file.writeBytes(bytes)
        assertFailsWith<AtRest.Unreadable> { AtRest.readText(file) }
        file.writeBytes(bytes.copyOf(10))
        assertFailsWith<AtRest.Unreadable> { AtRest.readText(file) }
    }

    @Test
    fun aKeyThatIsMissingForAMomentIsNotMistakenForDamage() {
        val key = newKey()
        AtRest.install { key }
        val file = File(dir, "MEMORY.md")
        AtRest.writeTextAtomic(file, "# Memory\n- likes tea\n")
        AtRest.install { null }
        assertFailsWith<AtRest.KeyUnavailable> { AtRest.readText(file) }
        AtRest.install { key }
        assertEquals("# Memory\n- likes tea\n", AtRest.readText(file))
    }

    @Test
    fun aCopySetAsideIsNeverReplacedByALaterOne() {
        val file = File(dir, "MEMORY.md")
        file.writeText("first")
        AtRest.setAside(file)
        file.writeText("second")
        AtRest.setAside(file)
        assertEquals("first", File(dir, "MEMORY.md.unreadable").readText())
        assertEquals("second", File(dir, "MEMORY.md.unreadable.1").readText())
    }

    @Test
    fun deletingRemovesTheCopiesSetAsideAndNothingElse() {
        val file = File(dir, "abc.json")
        file.writeText("one"); AtRest.setAside(file)
        file.writeText("two"); AtRest.setAside(file)
        val other = File(dir, "abcd.json.unreadable").apply { writeText("someone else") }
        val note = File(dir, "abc.json.unreadable.notes").apply { writeText("not a copy") }
        AtRest.dropSetAside(file)
        assertFalse(File(dir, "abc.json.unreadable").exists())
        assertFalse(File(dir, "abc.json.unreadable.1").exists())
        assertTrue(other.exists())
        assertTrue(note.exists())
    }
}
