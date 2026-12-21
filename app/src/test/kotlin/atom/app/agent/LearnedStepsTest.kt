package atom.app.agent

import atom.core.llm.ChatMessage
import atom.core.llm.ContentPart
import atom.core.llm.Role
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class LearnedStepsTest {
    private fun call(name: String, args: String, result: String?, error: Boolean = false) = LearnedSteps.Call(name, args, result, error)

    private val orderRun = listOf(
        call("read_screen", "{}", "app: launcher"),
        call("open_app", """{"app":"swiggy"}""", "Opened Swiggy (in.swiggy.android)"),
        call("tap", """{"id":"n4"}""", "Tapped n4 \"Reorder\"\nOutcome: done"),
        call("tap", """{"id":"n9"}""", "Tapped n9 \"Biryani House\"\nOutcome: done"),
        call("type_text", """{"text":"no onions please","id":"n12"}""", "Typed 16 chars into n12"),
        call("tap", """{"id":"n20"}""", "Tapped n20 \"Proceed\""),
        call("tap", """{"id":"n21"}""", "Element n21 is stale", error = true),
    )

    @Test
    fun aVerifiedRunTeachesItsStepsWithoutWhatWasTyped() {
        val r = assertNotNull(LearnedSteps.learn("Order my usual from Biryani House on Swiggy", orderRun, now = 1))
        assertEquals(listOf("Swiggy"), r.apps)
        assertEquals(
            listOf("open the app Swiggy", "tap \"Reorder\"", "tap the item named in the request", "type the text", "tap \"Proceed\""),
            r.steps,
        )
        assertFalse(r.steps.any { "onions" in it }, "typed text is never kept")
    }

    @Test
    fun aRunThatNeverOpenedAnAppTeachesNothing() {
        assertNull(LearnedSteps.learn("Turn on do not disturb", listOf(call("set_dnd", "{}", "DND on")), now = 1))
    }

    @Test
    fun aSimilarRequestForTheSameAppMatches() {
        val saved = listOf(assertNotNull(LearnedSteps.learn("Order my usual from Biryani House on Swiggy", orderRun, now = 1)))
        assertNotNull(LearnedSteps.match("order my usual on swiggy", saved))
        assertNull(LearnedSteps.match("order my usual on zomato", saved), "another app")
        assertNull(LearnedSteps.match("what's the weather", saved))
    }

    @Test
    fun theHintGoesOnTheLatestUserMessageOnly() {
        val msgs = listOf(
            ChatMessage(Role.User, listOf(ContentPart.Text("first"))),
            ChatMessage(Role.Assistant, listOf(ContentPart.Text("ok"))),
            ChatMessage(Role.User, listOf(ContentPart.Text("order my usual on swiggy"))),
        )
        val out = LearnedSteps.withHint(msgs, "[Steps]")
        assertEquals("first", out[0].text)
        assertTrue(out[2].text.endsWith("[Steps]"))
        assertEquals(msgs, LearnedSteps.withHint(msgs, null))
    }

    @Test
    fun savingKeepsOneRoutinePerRequestAndSurvivesAReload() {
        val a = assertNotNull(LearnedSteps.learn("Order my usual from Biryani House on Swiggy", orderRun, now = 1))
        val b = a.copy(savedAt = 2)
        val list = LearnedSteps.add(LearnedSteps.add(emptyList(), a), b)
        assertEquals(1, list.size)
        val file = File.createTempFile("learned", ".json").apply { deleteOnExit() }
        LearnedSteps.save(file, list)
        assertEquals(list, LearnedSteps.load(file))
        assertEquals(emptyList(), LearnedSteps.load(File(file.path + ".missing")))
    }

    @Test
    fun eachRoutineShowsItsRequestAndCanBeForgottenAlone() {
        val a = assertNotNull(LearnedSteps.learn("Order my usual from Biryani House on Swiggy", orderRun, now = 1))
        val b = assertNotNull(LearnedSteps.learn("Order dinner from Pizza Place on Swiggy", orderRun, now = 2))
        assertEquals("Order my usual from Biryani House on Swiggy", LearnedSteps.title(a))
        val saved = LearnedSteps.add(LearnedSteps.add(emptyList(), a), b)
        assertEquals(listOf(b), LearnedSteps.without(saved, a))
        // A routine saved before requests were kept shows its words.
        assertEquals("order usual biryani", LearnedSteps.title(a.copy(request = "", words = listOf("order", "usual", "biryani"))))
    }

    @Test
    fun stepsThatFailTwiceInARowAreDropped() {
        val a = assertNotNull(LearnedSteps.learn("Order my usual from Biryani House on Swiggy", orderRun, now = 1))
        val b = assertNotNull(LearnedSteps.learn("Order dinner from Pizza Place on Swiggy", orderRun, now = 2))
        val saved = LearnedSteps.add(LearnedSteps.add(emptyList(), a), b)
        val once = LearnedSteps.missed(saved, a)
        assertEquals(1, once.first { it.savedAt == 1L }.misses, "one failure is counted")
        assertEquals(0, once.first { it.savedAt == 2L }.misses, "the other routine is untouched")
        // The model is given the stored routine, which now carries its miss count.
        val twice = LearnedSteps.missed(once, once.first { it.savedAt == 1L })
        assertEquals(listOf(b), twice, "a second failure in a row drops it")
        // A routine that is no longer kept changes nothing.
        assertEquals(twice, LearnedSteps.missed(twice, a))
        // A run that works saves fresh steps for the request, which starts the count again.
        val fresh = assertNotNull(LearnedSteps.learn("Order my usual from Biryani House on Swiggy", orderRun, now = 3))
        assertEquals(0, LearnedSteps.add(once, fresh).first { it.savedAt == 3L }.misses)
        assertEquals(2, LearnedSteps.add(once, fresh).size, "the fresh steps replace the ones that failed")
    }

    private val noteRun = listOf(
        call("open_app", """{"app":"notes"}""", "Opened Notes (org.fossify.notes)"),
        call("tap", """{"id":"n3"}""", "Tapped n3 \"New note\"\nOutcome: done"),
        call("tap", """{"id":"n5"}""", "Tapped n5 \"Title\"\nOutcome: done"),
        call("type_text", """{"text":"Groceries"}""", "Typed 9 chars"),
        call("tap", """{"id":"n7"}""", "Tapped n7 \"OK\"\nOutcome: done"),
        call("tap", """{"id":"n9"}""", "Tapped n9 \"Note\"\nOutcome: done"),
        call("type_text", """{"text":"milk and eggs"}""", "Typed 13 chars"),
    )

    @Test
    fun whatTheRequestNamedBecomesABlank() {
        val r = assertNotNull(LearnedSteps.learn("Make a note called Groceries with the text milk and eggs", noteRun, now = 1))
        assertEquals("Make a note called {1} with the text {2}", r.template)
        assertEquals(
            listOf("open the app Notes", "tap \"New note\"", "tap \"Title\"", "type {1}", "tap \"OK\"", "tap \"Note\"", "type {2}"),
            r.filled,
        )
        // The readable steps keep no typed text, as before.
        assertFalse(r.steps.any { "Groceries" in it || "milk" in it })
        assertFalse(r.filled.any { "Groceries" in it || "milk" in it })
    }

    @Test
    fun aRequestOfTheSameShapeFillsTheBlanks() {
        assertEquals(
            mapOf(1 to "Packing", 2 to "passport, charger"),
            LearnedSteps.fill("Make a note called {1} with the text {2}", "make a note called  Packing with the text passport, charger."),
        )
        assertNull(LearnedSteps.fill("Make a note called {1} with the text {2}", "Make a list called Packing"))
        assertNull(LearnedSteps.fill("", "anything"))
        assertNull(LearnedSteps.template("Open Notes", emptyList()))
    }

    @Test
    fun aRoutineWithTheSameShapeIsMatchedFirstAndReplacedByANewerOne() {
        val a = assertNotNull(LearnedSteps.learn("Make a note called Groceries with the text milk and eggs", noteRun, now = 1))
        assertEquals(a, LearnedSteps.match("Make a note called Packing with the text passport", listOf(a)))
        val b = a.copy(savedAt = 2, words = LearnedSteps.words("Make a note called Packing with the text passport"))
        assertEquals(listOf(b), LearnedSteps.add(listOf(a), b), "one routine per shape and app")
    }
}
