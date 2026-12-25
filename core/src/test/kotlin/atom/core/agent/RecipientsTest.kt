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

    @Test
    fun aMessageAsksWhenTheUserAskedOnlyForACall() {
        // Asked to "Call 5551234", the small model texted that number "I'm on my way." instead.
        assertTrue(Recipients.callOnly("send_message", "Call 5551234"))
        assertTrue(Recipients.callOnly("reply_to_notification", "ring mom"))
        assertTrue(Recipients.callOnly("send_message", "मम्मी को कॉल करो"))
        val ask = Recipients.askCallOnly("send_message", "5551234", buildJsonObject { put("text", "I'm on my way.") })
        assertTrue(ask.startsWith("Send \"I'm on my way.\" to 5551234?"), ask)
        assertTrue("asked for a call" in ask, ask)
        // The model is first told to call instead; nothing is sent.
        val steer = Recipients.steerToCall("5551234")
        assertTrue("Nothing was sent" in steer && "phone_call" in steer && "5551234" in steer, steer)
    }

    @Test
    fun aRequestThatIsOnlyACallNamesWhoToCall() {
        assertEquals("5551234", Recipients.callRequestTarget("Call 5551234"))
        assertEquals("mum", Recipients.callRequestTarget("please ring mum now."))
        assertEquals("+44 20 7946 0000", Recipients.callRequestTarget("Atom, dial +44 20 7946 0000"))
        assertEquals("Priya Sharma", Recipients.callRequestTarget("Can you call Priya Sharma?"))
        assertEquals(null, Recipients.callRequestTarget("call me later"))
        assertEquals(null, Recipients.callRequestTarget("call it off"))
        assertEquals(null, Recipients.callRequestTarget("call mum and tell her I'm late"))
        assertEquals(null, Recipients.callRequestTarget("call Sam about dinner"))
        assertEquals(null, Recipients.callRequestTarget("Text Sam that I'll call later"))
        assertEquals(null, Recipients.callRequestTarget("what's the weather"))
        // As the model gets it: the app adds the time, and steps that worked before, as paragraphs of their own.
        assertEquals("5551234", Recipients.callRequestTarget("Call 5551234\n\n[Current time: Thursday 10 December 2026, 07:01]"))
        assertEquals(
            "mum",
            Recipients.callRequestTarget("call mum\n\n[Current time: Thu 07:01]\n\n[Steps that worked for a similar request before: call with phone_call. Use them as a guide.]"),
        )
        assertEquals(null, Recipients.callRequestTarget("Call mum\n\nand tell her I'm late\n\n[Current time: Thu 07:01]"))
    }

    @Test
    fun aMessageTheUserAskedForStillGoesInOneStep() {
        assertFalse(Recipients.callOnly("send_message", "Text 5551234 I'm on my way"))
        assertFalse(Recipients.callOnly("send_message", "Call mom and tell her I'm running late"))
        assertFalse(Recipients.callOnly("send_message", "I can't call Raj now, let him know I'll be late"))
        assertFalse(Recipients.callOnly("send_message", "Message Priya: see you soon"))
        assertFalse(Recipients.callOnly("send_message", "राहुल को बोलो कि मैं लेट हूँ"))
        // Without a call word nothing changes, and a call is never held by this check.
        assertFalse(Recipients.callOnly("send_message", "Priya, I'm on my way"))
        assertFalse(Recipients.callOnly("phone_call", "Call 5551234"))
    }

    @Test
    fun aRequestToSaveANewContactIsKnownByItsNumber() {
        assertEquals(
            Recipients.ContactAsk("Ravi Kumar", "9876543210"),
            Recipients.contactRequest("Open the Contacts app and add a new contact named Ravi Kumar with the phone number 9876543210."),
        )
        assertEquals(Recipients.ContactAsk("Mum", "98765 43210"), Recipients.contactRequest("save 98765 43210 as a contact called Mum"))
        assertEquals(Recipients.ContactAsk(null, "+91 98765 43210"), Recipients.contactRequest("Add a contact for Asha, +91 98765 43210"))
        assertEquals("98765 43210", Recipients.contactRequest("Save 98765 43210 as Mum")?.number)
        // No number, or not a contact: nothing to hold the model to.
        assertEquals(null, Recipients.contactRequest("Add Ravi to my contacts"))
        assertEquals(null, Recipients.contactRequest("Save the 2024 report as a PDF"))
        assertEquals(null, Recipients.contactRequest("Call 9876543210"))
        val told = Recipients.contactNotSaved(Recipients.ContactAsk("Ravi Kumar", "9876543210"))
        assertTrue("add_contact with name=\"Ravi Kumar\" and phone=\"9876543210\"" in told, told)
    }

    private fun send(to: String, text: String) = buildJsonObject { put("to", to); put("text", text); put("app", "whatsapp") }
    private fun arg(o: kotlinx.serialization.json.JsonObject, k: String) = (o[k] as JsonPrimitive).content

    // Phone test zo, run 51817632868: asked "Text 5551234 that I'm running late", the small model sent the whole
    // instruction to "Mom", a name the user never wrote.
    @Test
    fun aMadeUpRecipientBecomesTheNumberTheUserGave() {
        val said = "Text 5551234 that I'm running late"
        val fixed = Recipients.corrected("send_message", send("Mom", said), said)
        assertEquals("5551234", arg(fixed, "to"))
        assertEquals("I'm running late", arg(fixed, "text"))
        assertEquals("whatsapp", arg(fixed, "app"))
        // Once put right, the user named who it goes to: nothing asks again.
        assertTrue(Recipients.named(arg(fixed, "to"), said))
        assertEquals("98765 43210", arg(Recipients.corrected("phone_call", buildJsonObject { put("to", "Dad") }, "please call 98765 43210"), "to"))
    }

    @Test
    fun onlyANumberTheUserAddressedIsUsed() {
        // A recipient the user named stays, and so does a number the model chose itself (it still asks first).
        val named = send("Mom", "I'm late")
        assertEquals(named, Recipients.corrected("send_message", named, "Text Mom and 5551234 that I'm late"))
        val number = send("5559999", "Hi")
        assertEquals(number, Recipients.corrected("send_message", number, "Text 5551234 hi"))
        // A number the user only mentioned is nobody to send to; two addressed numbers are not one.
        val made = send("Dad", "My new number is 5551234")
        assertEquals(made, Recipients.corrected("send_message", made, "Tell everyone my new number is 5551234"))
        assertEquals(made, Recipients.corrected("send_message", made, "Text 5551234 and text 5559876 that I'm late"))
        assertNull(Recipients.addressedNumber("[Current time: 2026-12-25 09:00]\n\nRemind me at 9"))
        // Other tools are left alone.
        val reply = buildJsonObject { put("from", "Sam"); put("text", "ok") }
        assertEquals(reply, Recipients.corrected("reply_to_notification", reply, "Text 5551234 ok"))
    }

    @Test
    fun aMessageIsCutOnlyWhenItRepeatsTheUsersInstruction() {
        val said = "Message 5551234: see you at 7"
        assertEquals("See you at 7", arg(Recipients.corrected("send_message", send("5551234", said), said), "text"))
        // Words the model wrote itself are sent as they are.
        val own = send("5551234", "Text 5551234 that I'm on my way")
        assertEquals(own, Recipients.corrected("send_message", own, "Text 5551234 that I'm running late"))
        val plain = send("5551234", "I'm running late")
        assertEquals(plain, Recipients.corrected("send_message", plain, "Text 5551234 that I'm running late"))
    }
}
