package atom.device.messaging

import atom.device.screen.VisibleNode
import java.util.Locale

/**
 * WhatsApp calls, as pure rules so they are unit-tested; [atom.device.tools.MessageTools] does the lookups and taps.
 *
 * WhatsApp adds a "voice call" and a "video call" row to each contact it knows (MIME types below, the WhatsApp id
 * such as "919812345678@s.whatsapp.net" in DATA1). Viewing such a row starts the call. When the row is missing
 * (contact sync off, a number not saved), the chat opens instead and its Voice call or Video call button is tapped;
 * WhatsApp may then ask "Start voice call?", whose Call button is tapped too.
 */
internal object WhatsAppCall {
    const val VOICE_MIME = "vnd.android.cursor.item/vnd.com.whatsapp.voip.call"
    const val VIDEO_MIME = "vnd.android.cursor.item/vnd.com.whatsapp.video.call"
    const val VOICE_MIME_BUSINESS = "vnd.android.cursor.item/vnd.com.whatsapp.w4b.voip.call"
    const val VIDEO_MIME_BUSINESS = "vnd.android.cursor.item/vnd.com.whatsapp.w4b.video.call"

    /** The contact rows that start a call of this kind, for WhatsApp ([business] false) or WhatsApp Business. */
    fun mimes(video: Boolean, business: Boolean): String = when {
        business -> if (video) VIDEO_MIME_BUSINESS else VOICE_MIME_BUSINESS
        else -> if (video) VIDEO_MIME else VOICE_MIME
    }

    /** The chat link without a message, for when no call row is found. */
    fun chatLink(digits: String): String = "https://api.whatsapp.com/send?phone=" + digits.filter { it in '0'..'9' }

    /**
     * True when the WhatsApp id [jid] ("919812345678@s.whatsapp.net") is the number [digits] (international, no "+").
     * A number saved without its country code still matches on its last [LOCAL_DIGITS] digits.
     */
    fun sameNumber(jid: String?, digits: String): Boolean {
        val a = jid?.substringBefore('@')?.filter { it in '0'..'9' }.orEmpty()
        val b = digits.filter { it in '0'..'9' }
        if (a.isEmpty() || b.isEmpty()) return false
        if (a == b) return true
        return a.length >= LOCAL_DIGITS && b.length >= LOCAL_DIGITS && a.takeLast(LOCAL_DIGITS) == b.takeLast(LOCAL_DIGITS)
    }

    /**
     * The index in [nodes] of the button to tap next on WhatsApp's screens: the chat's Voice call (or Video call)
     * button, or the Call button of the "Start voice call?" question. Matched by its whole label, so "Video call"
     * is never tapped for a voice call. [again]: a button was tapped already, so the question's Call button comes
     * first (the chat's own button can still be in the dump behind it). Null when there is none.
     */
    fun button(nodes: List<VisibleNode>, video: Boolean, again: Boolean = false): Int? {
        val words = (if (video) VIDEO_WORDS else VOICE_WORDS).let { w -> if (again) w.drop(1) + w.first() else w }
        fun rank(n: VisibleNode): Int? {
            if (!n.enabled || !n.clickable || n.editable || n.box.isEmpty) return null
            return listOf(words.indexOf(said(n.description)), words.indexOf(said(n.text))).filter { it >= 0 }.minOrNull()
        }
        return nodes.indices.mapNotNull { i -> rank(nodes[i])?.let { i to it } }.minByOrNull { it.second }?.first
    }

    /** Labels of the button to tap, the most telling first. */
    private val VOICE_WORDS = listOf("voice call", "start voice call", "start call", "call", "audio call")
    private val VIDEO_WORDS = listOf("video call", "start video call", "start call", "call")

    private fun said(label: String?): String =
        label?.trim()?.lowercase(Locale.ROOT)?.replace(Regex("[^\\p{L}\\p{N}]+"), " ")?.trim().orEmpty()

    /** Digits of a local number, without the country code, that are enough to tell two numbers apart. */
    private const val LOCAL_DIGITS = 9
}
