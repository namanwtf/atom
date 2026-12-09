package atom.device.messaging

import atom.device.screen.Box
import atom.device.screen.VisibleNode
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class WhatsAppCallTest {
    private fun node(text: String? = null, desc: String? = null, clickable: Boolean = true) =
        VisibleNode(null, text, desc, clickable, false, true, Box(0, 0, 100, 100))

    @Test
    fun theCallRowForEachKindAndApp() {
        assertEquals("vnd.android.cursor.item/vnd.com.whatsapp.voip.call", WhatsAppCall.mimes(video = false, business = false))
        assertEquals("vnd.android.cursor.item/vnd.com.whatsapp.video.call", WhatsAppCall.mimes(video = true, business = false))
        assertEquals("vnd.android.cursor.item/vnd.com.whatsapp.w4b.voip.call", WhatsAppCall.mimes(video = false, business = true))
    }

    @Test
    fun aWhatsAppIdIsTheSameNumber() {
        assertTrue(WhatsAppCall.sameNumber("919812345678@s.whatsapp.net", "919812345678"))
        // Saved without the country code: the local digits still match.
        assertTrue(WhatsAppCall.sameNumber("919812345678@s.whatsapp.net", "9812345678"))
        assertFalse(WhatsAppCall.sameNumber("919812345678@s.whatsapp.net", "919812345679"))
        assertFalse(WhatsAppCall.sameNumber(null, "919812345678"))
        assertFalse(WhatsAppCall.sameNumber("12345@s.whatsapp.net", "912345"))
    }

    @Test
    fun theChatLinkHasNoMessage() {
        assertEquals("https://api.whatsapp.com/send?phone=919812345678", WhatsAppCall.chatLink("+91 98123 45678"))
    }

    @Test
    fun theButtonForTheKindOfCall() {
        val chat = listOf(node(desc = "Back"), node(desc = "Video call"), node(desc = "Voice call"), node(desc = "More options"))
        assertEquals(2, WhatsAppCall.button(chat, video = false))
        assertEquals(1, WhatsAppCall.button(chat, video = true))
        // "Start voice call?" with Cancel and Call.
        val ask = listOf(node(text = "Start voice call?", clickable = false), node(text = "CANCEL"), node(text = "CALL"))
        assertEquals(2, WhatsAppCall.button(ask, video = false))
        // The chat's button is still in the dump behind the question: once a button was tapped, Call goes first.
        assertEquals(2, WhatsAppCall.button(listOf(node(desc = "Voice call"), node(text = "Cancel"), node(text = "Call")), video = false, again = true))
        assertNull(WhatsAppCall.button(listOf(node(desc = "Video call")), video = false))
        assertNull(WhatsAppCall.button(listOf(node(text = "Call history")), video = false))
    }
}
