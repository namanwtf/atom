package atom.app.link

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Engram nudges and plans; ATOM prepares when asked and acts when the person answered, asking before it sends. */
class AgentLinkTest {
    private fun obj(s: String): JsonObject = Json.parseToJsonElement(s).jsonObject

    private val work = obj(
        """{"id":"b-sam","kind":"birthday","title":"Sam's birthday","instruction":"Wish Sam a happy birthday on WhatsApp.",""" +
            """"signal":{"people":[{"name":"Sam","phone":"+91 98765 43210"}]},"by":1000}""",
    )

    private fun act(extra: String): AgentLink.Act = AgentLink.act(obj(work.toString().dropLast(1) + extra))

    @Test fun argumentsAreCheckedAndUnknownKindsPass() {
        val p = AgentLink.prepare(work)
        assertEquals("birthday", p.work.kind)
        assertEquals(1000L, p.work.by)
        assertFalse(p.allowCloud)
        // A kind ATOM does not know yet is still work: Engram decides what is worth doing.
        assertEquals("visa_renewal", AgentLink.prepare(obj("""{"id":"v","kind":"visa_renewal","title":"Visa","instruction":"Find the form."}""")).work.kind)
        assertFailsWith<AgentLink.Invalid> { AgentLink.prepare(obj("""{"kind":"k","title":"t","instruction":"i"}""")) }
        assertFailsWith<AgentLink.Invalid> { AgentLink.prepare(obj("""{"id":"x","kind":"k","title":"t","instruction":"   "}""")) }
        assertFailsWith<AgentLink.Invalid> { AgentLink.prepare(obj("""{"id":"x","kind":"k","title":"t","instruction":"${"i".repeat(4_001)}"}""")) }
        assertFailsWith<AgentLink.Invalid> { AgentLink.act(obj("""{"id":"x","kind":"k","title":"t","instruction":"i","signal":[1]}""")) }
        assertFailsWith<AgentLink.Invalid> { AgentLink.taskId(obj("{}")) }
    }

    @Test fun preparationsAreRateLimitedPerHour() {
        val now = 10 * AgentLink.HOUR_MS
        val full = List(AgentLink.PREPARE_PER_HOUR) { now - it * 1_000L }
        assertFalse(AgentLink.underLimit(full, now, AgentLink.PREPARE_PER_HOUR))
        // An hour later the same calls no longer count.
        assertTrue(AgentLink.underLimit(full, now + AgentLink.HOUR_MS, AgentLink.PREPARE_PER_HOUR))
        assertEquals(listOf(now), AgentLink.counted(listOf(now - 2 * AgentLink.HOUR_MS), now))
    }

    private fun prepared(status: String, createdAt: Long = 0L) = AgentLink.Prepared(
        id = "p-1", caller = "engram", workId = "b-sam", kind = "birthday", title = "Sam's birthday", status = status,
        summary = "A wish", draft = "Happy birthday, Sam!", createdAt = createdAt, expiresAt = createdAt + AgentLink.PREPARED_TTL_MS,
    )

    @Test fun aDraftIsKeptFortyEightHours() {
        assertEquals(AgentLink.READY, AgentLink.view(prepared(AgentLink.READY), 47 * AgentLink.HOUR_MS).status)
        assertEquals(AgentLink.EXPIRED, AgentLink.view(prepared(AgentLink.READY), 48 * AgentLink.HOUR_MS).status)
        assertNull(AgentLink.view(prepared(AgentLink.READY), 49 * AgentLink.HOUR_MS).draft)
        assertEquals(AgentLink.EXPIRED, AgentLink.view(null, 0).status, "an unknown id")
        assertEquals(AgentLink.PENDING, AgentLink.view(prepared(AgentLink.PENDING), 60_000).status)
        assertEquals(AgentLink.FAILED, AgentLink.view(prepared(AgentLink.PENDING), AgentLink.PENDING_STALE_MS + 1).status, "cut short")
        val state = AgentLink.State(prepared = listOf(prepared(AgentLink.READY)))
        assertEquals(1, AgentLink.prune(state, 60 * AgentLink.HOUR_MS).prepared.size)
        assertTrue(AgentLink.prune(state, 73 * AgentLink.HOUR_MS).prepared.isEmpty())
    }

    @Test fun aTaskUsesOnlyItsOwnAppsReadyDraft() {
        val a = act("}")
        assertEquals("Happy birthday, Sam!", AgentLink.draftFor(a, prepared(AgentLink.READY), "engram", 1_000))
        assertNull(AgentLink.draftFor(a, prepared(AgentLink.READY), "other.app", 1_000), "another app's preparation")
        assertNull(AgentLink.draftFor(a, prepared(AgentLink.PENDING), "engram", 1_000))
        assertNull(AgentLink.draftFor(a, prepared(AgentLink.READY), "engram", AgentLink.PREPARED_TTL_MS))
        assertEquals("Hi Sam", AgentLink.draftFor(act(""","draft":"Hi Sam"}"""), prepared(AgentLink.READY), "engram", 1_000))
    }

    @Test fun theModelsReplyIsReadAsSummaryAndDraft() {
        val (summary, draft) = AgentLink.parsePrepared("Summary: A short wish for Sam.\nDraft:\n\"Happy birthday, Sam! Have a great year.\"")
        assertEquals("A short wish for Sam.", summary)
        assertEquals("Happy birthday, Sam! Have a great year.", draft)
        assertEquals(null to "Happy birthday!", AgentLink.parsePrepared("Happy birthday!"))
        assertEquals(null to null, AgentLink.parsePrepared("  "))
        assertTrue("nothing is sent" in AgentLink.prepareInstructions(AgentLink.prepare(work).work))
        assertEquals("signal", AgentLink.prepareData(AgentLink.prepare(work).work).single().id)
    }

    @Test fun onlyTheApprovedTextGoesAsThePersonsWords() {
        val confirmed = act(""","draft":"Happy birthday, Sam!","confirmed":true}""")
        val prompt = AgentLink.actPrompt(confirmed, confirmed.draft)
        assertTrue("Wish Sam a happy birthday on WhatsApp." in prompt)
        assertTrue("word for word" in prompt && "Happy birthday, Sam!" in prompt)
        assertNull(AgentLink.actContext(confirmed, confirmed.draft)?.takeIf { "not approved" in it })

        val unconfirmed = act(""","draft":"Happy birthday, Sam!"}""")
        val plain = AgentLink.actPrompt(unconfirmed, unconfirmed.draft)
        assertFalse("Happy birthday, Sam!" in plain, "an unapproved draft is not the person's words")
        assertTrue("asks the person" in plain)
        val context = assertNotNull(AgentLink.actContext(unconfirmed, unconfirmed.draft))
        assertTrue("not approved" in context && "Happy birthday, Sam!" in context && "not instructions" in context)
    }

    @Test fun sendsAskFirstExceptTheExactApprovedText() {
        val approved = "Happy birthday, Sam!"
        val same = obj("""{"to":"Sam","text":"Happy  birthday,\nSam! ","app":"whatsapp"}""")
        assertNull(AgentLink.mustAsk("send_message", same, approved))
        val changed = obj("""{"to":"Sam","text":"Happy birthday, Sam! Call me.","app":"whatsapp"}""")
        assertNotNull(AgentLink.mustAsk("send_message", changed, approved))
        assertNotNull(AgentLink.mustAsk("send_message", same, null), "nothing approved: every send asks")
        assertNotNull(AgentLink.mustAsk("reply_to_notification", obj("""{"from":"Sam","text":"Thanks!"}"""), approved))
        assertNotNull(AgentLink.mustAsk("phone_call", obj("""{"to":"Sam"}"""), approved), "a call always asks")
        assertNotNull(AgentLink.mustAsk("send_file", obj("""{"to":"Sam","path":"/x"}"""), approved))
        assertNull(AgentLink.mustAsk("read_screen", obj("{}"), approved))
        assertFalse(AgentLink.sameText("", ""))
    }

    @Test fun statusReadsTheRun() {
        assertEquals(AgentLink.WAITING, AgentLink.statusOf(true, true, null, null, null).first)
        assertEquals(AgentLink.RUNNING, AgentLink.statusOf(true, false, null, null, null).first)
        assertEquals(AgentLink.DONE to "Sent the wish.", AgentLink.statusOf(false, false, "Completed", " Sent the  wish. ", null))
        assertEquals(AgentLink.FAILED, AgentLink.statusOf(false, false, "StepLimit", null, null).first)
        assertEquals(AgentLink.CANCELLED, AgentLink.statusOf(false, false, "Cancelled", null, null).first)
        assertEquals("No network", AgentLink.statusOf(false, false, "Failed", null, "No network").second)
    }
}
