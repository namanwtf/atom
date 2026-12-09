package atom.core.agent

import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class RecipientsTest {
    @Test
    fun aNamedContactGoesOutInOneStep() {
        assertTrue(Recipients.named("Mom", "Text mom I'm running late"))
        assertTrue(Recipients.named("Priya Sharma", "reply to Priya: see you soon"))
        assertTrue(Recipients.named("my wife", "Send my wife the photo from today"))
        assertTrue(Recipients.named("राहुल", "राहुल को मैसेज करो कि मैं लेट हूँ"))
    }

    @Test
    fun aNamedNumberMatchesWhateverItsFormat() {
        assertTrue(Recipients.named("1234567890", "Text the number 1234567890: I'm running late."))
        assertTrue(Recipients.named("+91 98765 43210", "call 98765-43210"))
        assertTrue(Recipients.named("9876543210", "message +91 (98765) 43210 please"))
    }

    @Test
    fun someoneTheUserNeverMentionedAsksFirst() {
        // The small model read "Reply with just the word TWO" as a reply to a notification from a test number.
        assertFalse(Recipients.named("1234567890", "Reply with just the word TWO."))
        assertFalse(Recipients.named("Rahul", "Text mom I'm running late"))
        assertFalse(Recipients.named("the family group", "what is on my calendar today?"))
        assertFalse(Recipients.named("5551234567", "call 555 0000"))
    }

    @Test
    fun onlyToolsThatReachSomeoneAreChecked() {
        val args = buildJsonObject { put("to", "Mom"); put("from", "Raj") }
        assertEquals("Mom", Recipients.recipient("send_message", args))
        assertEquals("Mom", Recipients.recipient("phone_call", args))
        assertEquals("Raj", Recipients.recipient("reply_to_notification", args))
        assertNull(Recipients.recipient("read_screen", args))
        assertNull(Recipients.recipient("send_message", buildJsonObject { put("to", JsonPrimitive("  ")) }))
    }

    @Test
    fun theQuestionSaysWhatWouldBeSent() {
        val ask = Recipients.ask("reply_to_notification", "1234567890", buildJsonObject { put("text", "TWO") })
        assertTrue("Reply to 1234567890: \"TWO\"" in ask, ask)
        assertTrue("did not name" in ask, ask)
        assertTrue(Recipients.ask("phone_call", "Raj", buildJsonObject {}).startsWith("Call Raj?"))
    }
}
