package atom.app.link

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlin.test.Test
import kotlin.test.assertEquals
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
}
