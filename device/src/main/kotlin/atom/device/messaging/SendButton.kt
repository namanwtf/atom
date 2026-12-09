package atom.device.messaging

import atom.core.tool.ActionOutcome
import atom.device.screen.Box
import atom.device.screen.SensitiveTaps
import atom.device.screen.VisibleNode
import java.util.Locale

/**
 * Finding a chat's Send button and telling whether a message went out, over the visible nodes of the screen. Pure,
 * so it is unit-tested; [atom.device.tools.MessageTools] does the reading and the tapping.
 */
internal object SendButton {
    /** Send buttons of common apps, by view id: found anywhere on screen. */
    val KNOWN_IDS: Set<String> = setOf(
        "com.whatsapp:id/send",
        "com.whatsapp.w4b:id/send",
        "com.google.android.apps.messaging:id/send_message_button_icon",
        "com.google.android.apps.messaging:id/send_message_button_container",
        "com.google.android.apps.messaging:id/send_message_button",
        "com.samsung.android.messaging:id/send_button",
        "com.samsung.android.messaging:id/send_button1",
        "com.samsung.android.messaging:id/send_button2",
        "com.android.messaging:id/send_message_button",
        "com.android.mms:id/send_button_sms",
        "com.android.mms:id/send_button",
    )

    /** Words of buttons next to Send that are not Send (attach, voice note, schedule...). */
    private val NOT_SEND = setOf(
        "attach", "attachment", "attachments", "voice", "audio", "record", "mic", "microphone", "camera", "emoji",
        "sticker", "stickers", "gif", "schedule", "scheduled", "later", "photo", "gallery", "media", "location", "contact",
        "file", "money", "payment", "pay",
    )

    /** How far down the screen a Send button found only by its words must be (its centre below this share). */
    private const val LOW_SHARE = 0.55

    /** A label longer than this is a message, not a button. */
    private const val MAX_LABEL = 40

    /**
     * The index of the Send button in [nodes], or null when there is none. Known view ids first (anywhere), then a
     * view id with the word "send", then a clickable node whose description or text is "Send" ("Send SMS", "Send
     * message"), the last two only in the lower part of [screen]. Among equals the lowest, then the rightmost.
     */
    fun pick(nodes: List<VisibleNode>, screen: Box): Int? {
        val low = screen.top + (screen.height * LOW_SHARE).toInt()
        fun tier(n: VisibleNode): Int? {
            if (!n.enabled || n.box.isEmpty || n.editable) return null
            // Never a button that pays, deletes or posts ("Send money"): those go through the tap tool's approval.
            if (SensitiveTaps.kind(n.description) != null || SensitiveTaps.kind(n.text) != null) return null
            val id = n.viewId?.lowercase(Locale.ROOT)
            if (id != null && id in KNOWN_IDS) return 0
            if (n.box.centerY < low) return null
            if (id != null && idSaysSend(id)) return 1
            if (n.clickable && (saysSend(n.description) || saysSend(n.text))) return 2
            return null
        }
        return nodes.indices
            .mapNotNull { i -> tier(nodes[i])?.let { i to it } }
            .minWithOrNull(
                compareBy<Pair<Int, Int>> { it.second }
                    .thenByDescending { nodes[it.first].box.bottom }
                    .thenByDescending { nodes[it.first].box.right },
            )
            ?.first
    }

    /** "send", "send_button1", "Compose:Draft:Send": a word of the view id (after "id/") is "send". */
    fun idSaysSend(viewId: String): Boolean {
        val words = words(viewId.substringAfter(":id/"))
        return words.any { it == "send" || it.matches(Regex("send\\d+")) } && words.none { it in NOT_SEND }
    }

    /** "Send", "send message", "Send SMS"; not "Sending…", "Sender" or "Send voice message". */
    fun saysSend(label: String?): Boolean {
        val t = label?.trim() ?: return false
        if (t.isEmpty() || t.length > MAX_LABEL) return false
        val words = words(t)
        return words.firstOrNull() == "send" && words.none { it in NOT_SEND }
    }

    private fun words(s: String): List<String> =
        s.replace(Regex("(\\p{Ll})(\\p{Lu})"), "$1 $2").lowercase(Locale.ROOT).split(Regex("[^\\p{L}\\p{N}]+")).filter { it.isNotEmpty() }

    /** True when a text field on screen holds [message]. */
    fun composerHolds(nodes: List<VisibleNode>, message: String): Boolean = nodes.any { it.editable && holds(it.text, message) }

    /** True when a text field is on screen (the chat's message box). */
    fun hasComposer(nodes: List<VisibleNode>): Boolean = nodes.any { it.editable && it.enabled }

    /** How many nodes outside the text fields show [message]: its bubbles in the chat. */
    fun shownInChat(nodes: List<VisibleNode>, message: String): Int =
        nodes.count { !it.editable && (holds(it.text, message) || holds(it.description, message)) }

    /**
     * What a tap on Send did: one more bubble shows the message ([ActionOutcome.Confirmed], even when the box still
     * reports the text: Google Messages keeps it there for its screen reader a while after sending); it is still in
     * the box and no new bubble showed ([ActionOutcome.Failed]); it left the box but no new bubble showed: unconfirmed.
     */
    fun outcome(composerStill: Boolean, shownBefore: Int, shownAfter: Int): ActionOutcome = when {
        shownAfter > shownBefore -> ActionOutcome.Confirmed
        composerStill && shownAfter <= shownBefore -> ActionOutcome.Failed
        else -> ActionOutcome.Unconfirmed
    }

    /** The start of the message is enough: a bubble may wrap or an app may cut a long one. */
    private const val NEEDLE = 60

    private fun holds(shown: String?, message: String): Boolean {
        val needle = norm(message).take(NEEDLE).trim()
        if (needle.isEmpty() || shown.isNullOrBlank()) return false
        return norm(shown).contains(needle)
    }

    private fun norm(s: String): String = s.replace(Regex("\\s+"), " ").trim().lowercase(Locale.ROOT)
}
