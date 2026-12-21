package atom.extend

import atom.extend.memory.MemoryItems
import atom.extend.memory.MemoryText
import atom.extend.skills.BuiltInSkills
import atom.extend.skills.SkillCopies
import atom.extend.skills.SkillCopy
import atom.extend.skills.SkillException
import atom.extend.skills.SkillStore
import kotlinx.coroutines.runBlocking
import java.io.File
import java.nio.file.Files as NioFiles
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class MemoryLinkTest {
    private fun md(name: String) = "---\nname: $name\ndescription: Does $name things. Use when asked.\n---\n\n# $name\nSteps.\n"

    private object NoBuiltIns : BuiltInSkills {
        override fun names() = emptyList<String>()
        override fun files(name: String) = emptyList<String>()
        override fun read(name: String, path: String): ByteArray? = null
    }

    @Test fun memoryIsSplitIntoSingleEntries() {
        val text = """
            |# Core memory
            |
            |- Name: Naman
            |- Prefers metric units
            |
            |# Food preferences
            |
            |* Vegetarian
            |1. No onion on Tuesdays
            |```
            |- not an entry
            |```
            |<!-- a comment -->
            |---
            |A plain line under food.
            |- Name: Naman
        """.trimMargin()
        val entries = MemoryItems.split(text)
        assertEquals(
            listOf("Name: Naman", "Prefers metric units", "Vegetarian", "No onion on Tuesdays", "A plain line under food."),
            entries.map { it.text },
        )
        assertEquals("Core memory", entries[0].section)
        assertEquals(false, entries[0].preference)
        // A preference by its words, and every entry of a preferences section.
        assertEquals(true, entries[1].preference)
        assertTrue(entries.drop(2).all { it.preference && it.section == "Food preferences" })
    }

    @Test fun theStartingTemplateHasNoEntriesAndLongLinesAreCut() {
        assertEquals(emptyList(), MemoryItems.split(MemoryText.TEMPLATE))
        assertEquals(emptyList(), MemoryItems.split(""))
        val long = "- " + "word ".repeat(100)
        val cut = MemoryItems.split(long).single().text
        assertTrue(cut.length <= MemoryItems.MAX_CHARS)
        assertTrue(cut.endsWith("…"))
    }

    @Test fun aCopyLeavesOutLargeFilesAndKeepsWithinTheTotal() {
        val files = mapOf(
            "SKILL.md" to md("forms").toByteArray(),
            "a.md" to ByteArray(10_000),
            "big.bin" to ByteArray(SkillCopies.MAX_FILE + 1),
            "c.md" to ByteArray(30_000),
        )
        val packed = assertNotNull(SkillCopies.pack("forms", files.map { it.key to it.value.size.toLong() }, { files[it] }, budget = 35_000))
        assertEquals(md("forms"), packed.copy.skillMd)
        assertEquals(setOf("a.md"), packed.copy.files.keys)
        assertEquals(listOf("big.bin", "c.md"), packed.left)
        assertNull(SkillCopies.pack("forms", emptyList(), { null }))
    }

    @Test fun aRestoredCopyIsCheckedLikeAnyOtherSkill(): Unit = runBlocking {
        val root = NioFiles.createTempDirectory("restore").toFile()
        val store = SkillStore(root, NoBuiltIns)
        val staging = store.newStaging()
        assertFailsWith<SkillException> { SkillCopies.stage(SkillCopy("forms", md("other"), emptyMap()), staging) }
        assertFailsWith<SkillException> { SkillCopies.stage(SkillCopy("forms", md("forms"), mapOf("../x" to ByteArray(1))), store.newStaging()) }
        assertFailsWith<SkillException> { SkillCopies.stage(SkillCopy("forms", "no frontmatter", emptyMap()), store.newStaging()) }

        val report = SkillCopies.install(
            store,
            listOf(
                SkillCopy("forms", md("forms"), mapOf("ref/notes.md" to "hello".toByteArray())),
                SkillCopy("bad", "no frontmatter", emptyMap()),
            ),
        )
        assertEquals(listOf("forms"), report.installed)
        assertTrue(report.skipped.single().startsWith("bad"))
        assertEquals("hello", File(store.userSkillDir("forms"), "ref/notes.md").readText())
        // A skill already on the phone is never replaced by a copy.
        val again = SkillCopies.install(store, listOf(SkillCopy("forms", md("forms").replace("Steps.", "Other."), emptyMap())))
        assertEquals(emptyList(), again.installed)
        assertTrue(File(store.userSkillDir("forms"), "SKILL.md").readText().contains("Steps."))
    }
}
