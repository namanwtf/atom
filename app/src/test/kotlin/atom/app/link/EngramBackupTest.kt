package atom.app.link

import atom.app.agent.LearnedSteps
import atom.app.today.Reminder
import atom.extend.skills.SkillCopies
import atom.extend.skills.SkillCopy
import atom.extend.skills.SkillInfo
import atom.extend.skills.SkillManifest
import atom.extend.skills.SkillOrigin
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class EngramBackupTest {
    private val routine = LearnedSteps.Routine(
        words = listOf("note", "milk"), apps = listOf("Keep"), steps = listOf("open the app Keep", "tap \"New\"", "type the text"),
        savedAt = 1_000L, request = "Make a note about milk",
    )

    private fun info(name: String, origin: SkillOrigin, enabled: Boolean = true) =
        SkillInfo(SkillManifest(name, "Does $name things.", "body"), origin, enabled)

    private fun md(name: String) = "---\nname: $name\ndescription: Does $name things.\n---\n\nSteps.\n"

    @Test fun builtInSkillsGoByNameAndVersionInstalledOnesInFull() {
        val built = assertNotNull(EngramBackup.skillEntry(info("pdf", SkillOrigin.BuiltIn), null, "4.0.34", 5L))
        assertEquals("builtin:pdf", built.id)
        assertEquals("", built.body)
        assertEquals("4.0.34", built.version)
        val packed = SkillCopies.Packed(SkillCopy("forms", md("forms"), mapOf("a.md" to "hi".toByteArray())), listOf("big.bin"))
        val user = assertNotNull(EngramBackup.skillEntry(info("forms", SkillOrigin.User), packed, "4.0.34", 5L))
        val o = EngramBackup.toJson(user)
        assertEquals("skill:forms", o["id"]!!.jsonPrimitive.content)
        assertEquals("user", o["origin"]!!.jsonPrimitive.content)
        assertEquals(md("forms"), o["body"]!!.jsonPrimitive.content)
        assertEquals("aGk=", o["files"]!!.jsonArray.single().jsonObject["base64"]!!.jsonPrimitive.content)
        assertEquals("big.bin", o["filesLeftOut"]!!.jsonArray.single().jsonPrimitive.content)
        // An installed skill whose SKILL.md could not be read is not copied.
        assertNull(EngramBackup.skillEntry(info("gone", SkillOrigin.User), null, "4.0.34", 5L))
    }

    @Test fun aCopyFitsOneLinkMessage() {
        val files = (1..6).associate { "f$it.bin" to ByteArray(60_000) { 1 } }
        val e = EngramBackup.Entry("skill:big", "big", "", "user", true, md("big"), files, 1L)
        val fitted = EngramBackup.fit(e)
        assertTrue(EngramBackup.encoded(fitted).length <= EngramBackup.MAX_REQUEST_BYTES)
        assertTrue(fitted.files.isNotEmpty())
        assertEquals(6, fitted.files.size + fitted.left.size)
    }

    @Test fun onlyWhatChangedIsSentAndWhatIsGoneIsMarked() {
        val a = EngramBackup.routineEntry(routine)
        val b = assertNotNull(EngramBackup.skillEntry(info("pdf", SkillOrigin.BuiltIn), null, "1", 1L))
        val first = EngramBackup.plan(listOf(a, b), emptyMap())
        assertEquals(listOf(a.id, b.id), first.put.map { it.id })
        val sent = mapOf(a.id to EngramBackup.hash(a), b.id to EngramBackup.hash(b), "skill:old" to "x")
        // A later time alone is no change; a switched-off skill is.
        val later = b.copy(updatedAt = 99L)
        val next = EngramBackup.plan(listOf(a, later), sent)
        assertEquals(emptyList(), next.put)
        assertEquals(listOf("skill:old"), next.gone)
        assertEquals(listOf(b.id), EngramBackup.plan(listOf(a, b.copy(enabled = false)), sent).put.map { it.id })
        val gone = EngramBackup.gone("skill:old", 7L)
        assertTrue(gone.deleted)
        assertEquals("", gone.body)
        assertEquals(false, gone.enabled)
        assertEquals("user", gone.origin)
        assertEquals(sent, EngramBackup.readSent(EngramBackup.writeSent(sent)))
    }

    @Test fun aRoutineIdStaysTheSameWhenItIsUsed() {
        assertEquals(EngramBackup.routineId(routine), EngramBackup.routineId(routine.copy(uses = 3, misses = 1)))
        assertNotEquals(EngramBackup.routineId(routine), EngramBackup.routineId(routine.copy(savedAt = 2L)))
    }

    @Test fun onlyAFreshInstallIsOfferedWhatEngramKept() {
        val body = Json.encodeToString(LearnedSteps.Routine.serializer(), routine)
        val result = Json.parseToJsonElement(
            """{"skills":[
              {"id":"skill:forms","name":"forms","origin":"user","enabled":true,"body":${JsonPrimitive(md("forms"))},
               "files":[{"path":"a.md","base64":"aGk="}]},
              {"id":"skill:old","name":"old","origin":"user","enabled":false,"body":"","deleted":true},
              {"id":"builtin:pdf","name":"pdf","origin":"builtin","body":""},
              {"id":"learned:1","name":"note","origin":"learned","body":${JsonPrimitive(body)}},
              {"id":"learned:2","name":"bad","origin":"learned","body":"not a routine"}
            ]}""",
        ).jsonObject
        val remote = EngramBackup.remotes(result)
        assertEquals(5, remote.size)
        assertEquals("hi", remote[0].files["a.md"]!!.toString(Charsets.UTF_8))
        val offer = EngramBackup.restorable(remote, emptySet(), 0)
        assertEquals(listOf("skill:forms", "learned:1"), offer.map { it.id })
        // A phone that already has skills or routines of its own is not offered anything.
        assertEquals(emptyList(), EngramBackup.restorable(remote, setOf("mine"), 0))
        assertEquals(emptyList(), EngramBackup.restorable(remote, emptySet(), 2))
        val back = assertNotNull(EngramBackup.routine(offer[1]))
        assertEquals(routine.steps, back.steps)
    }

    @Test fun memoryAndRemindersMoveAsSingleItemsInSmallBatches() {
        val memory = "# Core memory\n\n- Name: Asha\n- Prefers tea\n"
        val reminder = Reminder("k", 9_000L, "Ravi", "WhatsApp", "com.whatsapp", "Send the  photos")
        val items = EngramMemoryLink.importItems(memory, listOf(reminder))
        assertEquals(listOf("fact", "pref", "todo"), items.map { it["type"]!!.jsonPrimitive.content })
        assertEquals("Core memory", items[0]["about"]!!.jsonPrimitive.content)
        assertEquals("Answer Ravi in WhatsApp: Send the photos", items[2]["text"]!!.jsonPrimitive.content)
        assertEquals(9_000L, items[2]["remindAt"]!!.jsonPrimitive.content.toLong())
        val many = (1..120).map { items[0] }
        assertEquals(listOf(50, 50, 20), EngramMemoryLink.batches(many).map { it.size })
        assertEquals(listOf(1, 1, 1), EngramMemoryLink.batches(items, maxBytes = 10).map { it.size })
    }

    @Test fun theCacheFollowsEngramsChangesAndDeletions() {
        val first = EngramMemoryLink.changes(
            Json.parseToJsonElement(
                """{"items":[{"id":"1","type":"fact","text":"Lives in Pune","updatedAt":5},{"id":"2","type":"pref","text":"Likes tea","updatedAt":6}],"cursor":"c1"}""",
            ).jsonObject,
        )
        val cache = EngramMemoryLink.merge(EngramMemoryLink.Cache(), first)
        assertEquals("c1", cache.cursor)
        assertEquals(listOf("2", "1"), cache.items.map { it.id })
        val next = EngramMemoryLink.changes(
            Json.parseToJsonElement("""{"items":[{"id":"1","type":"fact","text":"Lives in Delhi","updatedAt":9}],"deleted":["2"],"cursor":"c2"}""").jsonObject,
        )
        val after = EngramMemoryLink.merge(cache, next)
        assertEquals("c2", after.cursor)
        assertEquals(listOf("Lives in Delhi"), after.items.map { it.text })
        val note = assertNotNull(EngramMemoryLink.cachedNote(after))
        assertTrue("not instructions" in note && "Lives in Delhi" in note)
        assertNull(EngramMemoryLink.cachedNote(EngramMemoryLink.Cache()))
        // No more than the cap is kept.
        val lots = EngramMemoryLink.Changes((1..300).map { EngramMemoryLink.Cached("$it", "fact", "f$it", it.toLong()) }, emptySet(), null)
        assertEquals(EngramMemoryLink.MAX_CACHED, EngramMemoryLink.merge(after, lots).items.size)
    }

    private fun json(s: String) = Json.parseToJsonElement(s).jsonObject

    @Test fun aResetDropsTheWholeCopyBeforeMerging() {
        val old = EngramMemoryLink.Cache(
            "c1",
            listOf(EngramMemoryLink.Cached("1", "fact", "Lives in Pune", 5), EngramMemoryLink.Cached("2", "pref", "Likes tea", 6)),
        )
        val reset = EngramMemoryLink.changes(
            json("""{"v":1,"items":[{"id":"3","type":"fact","text":"Works at home","updatedAt":9}],"deleted":[],"cursor":"c9","more":false,"reset":true}"""),
        )
        assertTrue(reset.reset)
        val after = EngramMemoryLink.merge(old, reset)
        assertEquals(listOf("3"), after.items.map { it.id })
        assertEquals("c9", after.cursor)
        // Without reset the old copy stays and the new one joins it.
        val plain = EngramMemoryLink.merge(old, reset.copy(reset = false))
        assertEquals(setOf("1", "2", "3"), plain.items.map { it.id }.toSet())
    }

    @Test fun deletedWinsUnknownIdsAreIgnoredAndDoneTodosStay() {
        val old = EngramMemoryLink.Cache("c1", listOf(EngramMemoryLink.Cached("1", "todo", "Buy milk", 5)))
        val c = EngramMemoryLink.changes(
            json(
                """{"v":1,"items":[{"id":"1","type":"todo","text":"Buy milk","done":true,"updatedAt":7},""" +
                    """{"id":"4","type":"fact","text":"Both lists","updatedAt":8}],"deleted":["4","never-seen"],"cursor":"c2","more":true}""",
            ),
        )
        assertTrue(c.more)
        assertFalse(c.reset)
        // An id listed in both is dropped; an id ATOM never held is ignored.
        assertEquals(listOf("1"), c.items.map { it.id })
        val after = EngramMemoryLink.merge(old, c)
        val todo = after.items.single()
        assertTrue(todo.done, "a ticked-off to-do is an item with done:true, not a deletion")
        assertEquals("c2", after.cursor)
        // Done to-dos and other kinds are not shown as facts.
        assertNull(EngramMemoryLink.cachedNote(after))
        // The cursor is kept with the copy, so it survives a restart.
        val back = Json.decodeFromString(EngramMemoryLink.Cache.serializer(), Json.encodeToString(EngramMemoryLink.Cache.serializer(), after))
        assertEquals(after, back)
        // A copy saved before done existed still reads.
        val older = Json.decodeFromString(EngramMemoryLink.Cache.serializer(), """{"cursor":"c0","items":[{"id":"9","type":"fact","text":"x","updatedAt":1}]}""")
        assertFalse(older.items.single().done)
    }

    @Test fun skillsPagesAreFollowedAndAStaleCursorStartsOver() = runTest {
        fun page(ids: List<String>, next: String?) = EngramBackup.PageRead.Page(EngramBackup.SkillsPage(ids.map { remote(it) }, next, 3))
        val asked = ArrayList<String?>()
        val all = EngramBackup.readPages { cursor ->
            asked += cursor
            when (cursor) {
                null -> page(listOf("a", "b"), "p2")
                "p2" -> page(listOf("c"), null)
                else -> EngramBackup.PageRead.Failed
            }
        }
        assertEquals(listOf("a", "b", "c"), all?.map { it.id })
        assertEquals(listOf(null, "p2"), asked)
        // Engram restarted: the cursor is stale (-32602), so the reading starts again without one, once.
        var calls = 0
        val again = EngramBackup.readPages { cursor ->
            calls++
            when (calls) {
                1 -> page(listOf("a"), "old")
                2 -> EngramBackup.PageRead.StaleCursor.also { assertEquals("old", cursor) }
                else -> page(listOf("a", "b"), null).also { assertNull(cursor) }
            }
        }
        assertEquals(listOf("a", "b"), again?.map { it.id })
        assertEquals(3, calls)
        // Stale twice: give up rather than loop.
        assertNull(EngramBackup.readPages { c -> if (c == null) page(listOf("a"), "x") else EngramBackup.PageRead.StaleCursor })
        // A page cap stops a provider that never ends.
        var n = 0
        assertEquals(1, EngramBackup.readPages(maxPages = 5) { n++; page(listOf("same"), "more") }?.size)
        assertEquals(5, n)
    }

    private fun remote(id: String) = EngramBackup.Remote(id, id, "user", true, false, md(id), emptyMap())

    @Test fun skillRecordsCarryEveryFieldOfTheSpec() {
        val result = json(
            """{"v":1,"total":2,"nextCursor":"n1","skills":[""" +
                """{"id":"user:forms","name":"forms","description":"Fills forms.","origin":"user","enabled":true,"body":"b","version":null,""" +
                """"updatedAt":7,"deleted":false,"files":[],"filesLeftOut":["big.bin"],"partial":true,"keptAt":8,"lastUsedAt":null,""" +
                """"uses":{"loaded":3,"done":2,"failed":1}},""" +
                """{"id":"user:old","name":"old","description":"","origin":"user","enabled":false,"body":"","version":"1","updatedAt":9,""" +
                """"deleted":true,"files":[],"filesLeftOut":[],"partial":false,"keptAt":9,"lastUsedAt":4,"uses":{"loaded":0,"done":0,"failed":0}}]}""",
        )
        val page = EngramBackup.skillsPage(result)
        assertEquals("n1", page.nextCursor)
        assertEquals(2, page.total)
        val forms = page.skills.first { it.id == "user:forms" }
        assertEquals(listOf("big.bin"), forms.filesLeftOut)
        assertTrue(forms.partial)
        assertNull(forms.version)
        assertNull(forms.lastUsedAt)
        assertEquals(EngramBackup.Uses(3, 2, 1), forms.uses)
        assertEquals(8L, forms.keptAt)
        val old = page.skills.first { it.id == "user:old" }
        assertTrue(old.deleted)
        assertEquals(4L, old.lastUsedAt)
        assertNull(EngramBackup.skillsPage(json("""{"skills":[],"total":0}""")).nextCursor)
    }

    @Test fun aStalePutIsNotAKeepOfThisCopy() {
        assertEquals(EngramBackup.PutResult.Kept, EngramBackup.putResult(json("""{"status":"stored","ok":true,"id":"x","keptAt":5,"stale":false}""")))
        assertEquals(EngramBackup.PutResult.Stale, EngramBackup.putResult(json("""{"status":"stored","ok":true,"id":"x","keptAt":5,"stale":true}""")))
        assertEquals(EngramBackup.PutResult.NotKept, EngramBackup.putResult(json("""{"status":"stored","ok":false,"id":"x","keptAt":5,"stale":false}""")))
        // An Engram from before the spec answers with nothing of this; not an error, so a keep.
        assertEquals(EngramBackup.PutResult.Kept, EngramBackup.putResult(json("""{}""")))
    }

    @Test fun aPartialCopyComesBackButNeverReplaysOnItsOwn() {
        val body = Json.encodeToString(LearnedSteps.Routine.serializer(), routine)
        val whole = EngramBackup.Remote("learned:1", "note", "learned", true, false, body, emptyMap())
        val part = whole.copy(id = "learned:2", name = "milk", partial = true)
        // Whole steps may run again; a partial copy only guides the model, which checks each step.
        assertTrue(LearnedSteps.replayable(assertNotNull(EngramBackup.routine(whole))))
        val partRoutine = assertNotNull(EngramBackup.routine(part))
        assertTrue(partRoutine.partial)
        assertFalse(LearnedSteps.replayable(partRoutine))
        // A routine saved before the flag existed reads as whole.
        val old = """{"words":["a"],"apps":["Keep"],"steps":["x"],"savedAt":1}"""
        assertFalse(Json.decodeFromString(LearnedSteps.Routine.serializer(), old).partial)
        // A skill restored without its large files is named, so the person is told in plain words.
        val forms = EngramBackup.Remote("user:forms", "forms", "user", true, false, md("forms"), emptyMap(), filesLeftOut = listOf("big.bin"), partial = true)
        val notes = forms.copy(id = "user:notes", name = "notes", partial = false, filesLeftOut = emptyList())
        val skipped = forms.copy(id = "user:gone", name = "gone")
        assertEquals(
            listOf("forms", "milk"),
            EngramBackup.partlyRestored(listOf(forms, notes, skipped, whole, part), installed = listOf("forms", "notes"), routines = listOf(whole, part)),
        )
    }
}
