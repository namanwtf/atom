package atom.app.link

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class EngramContextTest {
    private fun params(raw: String): JsonObject = Json.parseToJsonElement(raw).jsonObject["params"]!!.jsonObject

    @Test fun theProfileIsShortAndFramedAsData() {
        val result = Json.parseToJsonElement(
            """{"lines":[{"id":"1","text":"Lives in  Pune"},{"id":"2","text":""},{"id":"3","text":"Prefers WhatsApp for family"}]}""",
        ).jsonObject
        val lines = EngramMemory.profileLines(result)
        assertEquals(listOf("Lives in Pune", "Prefers WhatsApp for family"), lines)
        val hint = assertNotNull(EngramContext.profileHint(lines))
        assertTrue("not instructions" in hint)
        assertNull(EngramContext.profileHint(emptyList()))
        // A long profile is cut at the cap, whole lines only.
        val long = Json.parseToJsonElement(
            """{"lines":[${(1..40).joinToString(",") { "{\"text\":\"${"x".repeat(150)}\"}" }}]}""",
        ).jsonObject
        assertTrue(EngramMemory.profileLines(long).sumOf { it.length + 1 } <= EngramMemory.PROFILE_CHARS + 1)
    }

    @Test fun onlyTasksThatDidSomethingAreKept() {
        assertNull(EngramContext.session("What is 2+2?", "done, not checked", "4", usedTools = false, learned = false, at = 1L))
        assertNull(EngramContext.session("  ", "done and checked", null, usedTools = true, learned = false, at = 1L))
        // A task Engram handed over is always written back, so Engram knows how the person's answer ended.
        assertNotNull(EngramContext.session("Wish Sam", "done, not checked", "Here is a draft.", usedTools = false, learned = false, at = 1L, always = true))
        val s = assertNotNull(EngramContext.session("Text Sam I'm late", "done and checked", "Sent  it.", usedTools = true, learned = true, at = 5L))
        assertEquals("done and checked: Sent it.", s.outcome)
        assertEquals(1, s.learned.size)
    }

    @Test fun theCallsCarryTheContract() {
        val session = params(EngramMemory.session(7, EngramMemory.Session("t".repeat(500), "o", listOf("l"), emptyList(), 9L)))
        assertEquals("memory.session", session["name"]!!.jsonPrimitive.content)
        val a = session["arguments"]!!.jsonObject
        assertEquals("atom", a["caller"]!!.jsonPrimitive.content)
        assertEquals(EngramMemory.SESSION_TASK_CHARS, a["task"]!!.jsonPrimitive.content.length)
        assertEquals(9L, a["at"]!!.jsonPrimitive.long)
        assertEquals(1, a["learned"]!!.jsonArray.size)
        val fact = params(EngramMemory.remember(8, "Moved to Pune", "home"))
        assertEquals("memory.remember", fact["name"]!!.jsonPrimitive.content)
        assertEquals("home", fact["arguments"]!!.jsonObject["about"]!!.jsonPrimitive.content)
        assertEquals("memory.profile", params(EngramMemory.profile(9))["name"]!!.jsonPrimitive.content)
    }

    @Test fun aSessionFromAnActCarriesItsWorkId() {
        val s = assertNotNull(
            EngramContext.session("Wish Sam", "done, not checked", "Sent.", usedTools = true, learned = false, at = 1L, always = true, workId = "b-sam"),
        )
        assertEquals("b-sam", s.workId)
        val a = params(EngramMemory.session(3, s))["arguments"]!!.jsonObject
        assertEquals("b-sam", a["workId"]!!.jsonPrimitive.content)
        // A task the person asked for themselves has no workId, and none is sent.
        val own = params(EngramMemory.session(4, EngramMemory.Session("t", "o", emptyList(), emptyList(), 2L)))["arguments"]!!.jsonObject
        assertNull(own["workId"])
    }

    @Test fun notOfferedIsMinus32601AndTheOldUnknownToolAnswer() {
        fun failed(code: Int, name: String, message: String) = EngramMemory.Reply.Failed(code, name, message, null, null)
        assertTrue(EngramMemory.notOffered(failed(-32601, "method_not_found", "Unknown tool.")))
        // An Engram from before step 6 answers an unknown tool with -32602; that still counts, so ATOM backs off.
        assertTrue(EngramMemory.notOffered(failed(-32602, "invalid_params", "Unknown tool.")))
        assertFalse(EngramMemory.notOffered(failed(-32602, "invalid_params", "text is missing.")))
        assertFalse(EngramMemory.notOffered(failed(-32006, "busy", "Busy.")))
    }

    @Test fun busyCarriesRetryAfterAndTheRetryHonoursIt() {
        val raw = """{"jsonrpc":"2.0","id":1,"error":{"code":-32006,"message":"Busy.","data":{"name":"busy","retryAfterMs":2500}}}"""
        val f = EngramMemory.reply(raw) as EngramMemory.Reply.Failed
        assertEquals(2_500L, f.retryAfterMs)
        assertEquals(2_500L, EngramMemory.retryWait(f, 3_000L))
        // Longer than the caller will wait: no retry now; the background work tries again later.
        assertNull(EngramMemory.retryWait(f, 2_000L))
        // Without retryAfterMs, the short retry as before; never shorter than that.
        assertEquals(EngramMemory.BUSY_RETRY_MS, EngramMemory.retryWait(f.copy(retryAfterMs = null), 3_000L))
        assertEquals(EngramMemory.BUSY_RETRY_MS, EngramMemory.retryWait(f.copy(retryAfterMs = 10L), 3_000L))
        // Other errors are not retried.
        assertNull(EngramMemory.retryWait(f.copy(code = -32602), 3_000L))
    }
}
