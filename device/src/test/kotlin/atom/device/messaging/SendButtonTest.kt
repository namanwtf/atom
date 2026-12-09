package atom.device.messaging

import atom.core.tool.ActionOutcome
import atom.device.screen.Box
import atom.device.screen.VisibleNode
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SendButtonTest {
    private val screen = Box(0, 0, 1080, 2400)

    private fun node(
        id: String? = null,
        text: String? = null,
        desc: String? = null,
        box: Box = Box(0, 0, 100, 100),
        clickable: Boolean = true,
        editable: Boolean = false,
        enabled: Boolean = true,
    ) = VisibleNode(id, text, desc, clickable, editable, enabled, box)

    private val composer = node("com.whatsapp:id/entry", "I'm running late", box = Box(40, 2200, 900, 2300), editable = true)

    @Test
    fun whatsAppSendByItsViewId() {
        val nodes = listOf(
            node("com.whatsapp:id/conversation_contact_name", "Sam", box = Box(150, 80, 600, 160)),
            composer,
            node("com.whatsapp:id/input_attach_button", desc = "Attach", box = Box(780, 2210, 860, 2290)),
            node("com.whatsapp:id/send", desc = "Send", box = Box(940, 2200, 1060, 2300)),
        )
        assertEquals(3, SendButton.pick(nodes, screen))
    }

    @Test
    fun googleMessagesSendByItsViewId() {
        val nodes = listOf(
            node("com.google.android.apps.messaging:id/compose_message_text", "On my way", box = Box(40, 2200, 900, 2300), editable = true),
            node("com.google.android.apps.messaging:id/send_message_button_icon", desc = "Send SMS", box = Box(940, 2200, 1060, 2300)),
        )
        assertEquals(1, SendButton.pick(nodes, screen))
    }

    @Test
    fun aNodeThatSaysSendNearTheBottom() {
        val nodes = listOf(
            node(text = "Send", box = Box(40, 200, 400, 260)), // a heading at the top: not the button
            composer,
            node(desc = "Send voice message", box = Box(800, 2200, 900, 2300)),
            node(desc = "Send message", box = Box(940, 2200, 1060, 2300)),
        )
        assertEquals(3, SendButton.pick(nodes, screen))
        // Words only count on something that takes clicks.
        assertNull(SendButton.pick(listOf(composer, node(desc = "Send", box = Box(940, 2200, 1060, 2300), clickable = false)), screen))
    }

    @Test
    fun aViewIdWithTheWordSend() {
        val nodes = listOf(composer, node("Compose:Draft:Send", box = Box(940, 2200, 1060, 2300)))
        assertEquals(1, SendButton.pick(nodes, screen))
        assertTrue(SendButton.idSaysSend("com.samsung.android.messaging:id/send_button1"))
        assertFalse(SendButton.idSaysSend("com.example:id/sender_name"))
        assertFalse(SendButton.idSaysSend("com.example:id/send_voice"))
    }

    @Test
    fun knownIdsComeBeforeWords() {
        val nodes = listOf(
            composer,
            node(desc = "Send", box = Box(800, 2300, 900, 2390)),
            node("com.whatsapp:id/send", box = Box(940, 2200, 1060, 2300)),
        )
        assertEquals(2, SendButton.pick(nodes, screen))
    }

    @Test
    fun aDisabledOrMissingButtonIsNone() {
        assertNull(SendButton.pick(listOf(composer, node("com.whatsapp:id/send", box = Box(940, 2200, 1060, 2300), enabled = false)), screen))
        assertNull(SendButton.pick(listOf(composer, node("com.whatsapp:id/voice_note_btn", desc = "Voice message", box = Box(940, 2200, 1060, 2300))), screen))
        assertNull(SendButton.pick(emptyList(), screen))
        // A button that pays is never taken for Send, whatever its id says.
        assertNull(SendButton.pick(listOf(composer, node("com.example:id/send", desc = "Send money", box = Box(940, 2200, 1060, 2300))), screen))
    }

    @Test
    fun labels() {
        assertTrue(SendButton.saysSend("Send"))
        assertTrue(SendButton.saysSend("SEND MESSAGE"))
        assertTrue(SendButton.saysSend("Send SMS"))
        assertFalse(SendButton.saysSend("Sending…"))
        assertFalse(SendButton.saysSend("Sender"))
        assertFalse(SendButton.saysSend("Send voice message"))
        assertFalse(SendButton.saysSend("Send me the report by Friday, and the slides too if you can please"))
        assertFalse(SendButton.saysSend(null))
    }

    @Test
    fun theMessageInTheBoxAndInTheChat() {
        val typed = listOf(composer, node(text = "See you soon", box = Box(100, 1800, 800, 1900), clickable = false))
        assertTrue(SendButton.composerHolds(typed, "I'm  running late"))
        assertEquals(0, SendButton.shownInChat(typed, "I'm running late"))
        val sent = listOf(
            composer.copy(text = null),
            node(text = "I'm running late", box = Box(300, 2000, 1000, 2100), clickable = false),
        )
        assertFalse(SendButton.composerHolds(sent, "I'm running late"))
        assertEquals(1, SendButton.shownInChat(sent, "I'm running late"))
        assertTrue(SendButton.hasComposer(sent))
    }

    @Test
    fun whatTheTapDid() {
        assertEquals(ActionOutcome.Confirmed, SendButton.outcome(composerStill = false, shownBefore = 0, shownAfter = 1))
        assertEquals(ActionOutcome.Failed, SendButton.outcome(composerStill = true, shownBefore = 0, shownAfter = 0))
        // A new bubble while the box still reports the text (Google Messages after an SMS went out): sent.
        assertEquals(ActionOutcome.Confirmed, SendButton.outcome(composerStill = true, shownBefore = 0, shownAfter = 1))
        // Left the box but not seen in the chat: not proven either way.
        assertEquals(ActionOutcome.Unconfirmed, SendButton.outcome(composerStill = false, shownBefore = 1, shownAfter = 1))
    }
}
