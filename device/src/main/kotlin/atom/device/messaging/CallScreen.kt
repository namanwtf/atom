package atom.device.messaging

import atom.device.screen.Box
import atom.device.screen.VisibleNode
import java.util.Locale

/**
 * The phone app's screens around a call, over the visible nodes: the dial pad's Call button (to start a call opened
 * with the number filled in) and the in-call screen's End call button (to see that the call started). Pure, so it is
 * unit-tested; [atom.device.tools.MessageTools] does the reading and the tapping.
 */
internal object CallScreen {
    /** Call buttons of common phone apps, by view id: found anywhere on screen. */
    val CALL_IDS: Set<String> = setOf(
        "com.google.android.dialer:id/dialpad_floating_action_button",
        "com.google.android.dialer:id/dialpad_voice_call_button",
        "com.android.dialer:id/dialpad_floating_action_button",
        "com.samsung.android.dialer:id/dialbutton",
        "com.samsung.android.dialer:id/dial_button",
        "com.samsung.android.dialer:id/voice_call_button",
        "com.android.contacts:id/call_button",
    )

    /** Labels of a dial pad's Call button. */
    private val CALL_WORDS = setOf("call", "dial", "voice call", "call button", "make call", "make a call", "start call", "audio call")

    /** Labels of the in-call screen's hang-up button. */
    private val END_WORDS = setOf("end call", "end", "hang up", "hangup", "end the call", "disconnect")

    /** View ids of hang-up buttons: a word is "end call", "endcall", "hangup"... */
    private val END_ID = Regex("""(?:^|[_.])(?:end_?call|hang_?up|incall_end|disconnect)""")

    /** How far down the screen a Call button found only by its words must be. */
    private const val LOW_SHARE = 0.5

    /**
     * The index of the dial pad's Call button in [nodes], or null. Known view ids first (anywhere), then a clickable
     * node in the lower half of [screen] labelled "Call", "Dial" or "Voice call" (not "Video call"). Among equals the
     * lowest, then the one nearest the middle.
     */
    fun callButton(nodes: List<VisibleNode>, screen: Box): Int? {
        val low = screen.top + (screen.height * LOW_SHARE).toInt()
        fun tier(n: VisibleNode): Int? {
            if (!n.enabled || n.box.isEmpty || n.editable) return null
            val id = n.viewId?.lowercase(Locale.ROOT)
            if (id != null && id in CALL_IDS) return 0
            if (n.box.centerY < low || !n.clickable) return null
            if (says(n.description, CALL_WORDS) || says(n.text, CALL_WORDS)) return 1
            return null
        }
        val mid = screen.left + screen.width / 2
        return nodes.indices
            .mapNotNull { i -> tier(nodes[i])?.let { i to it } }
            .minWithOrNull(
                compareBy<Pair<Int, Int>> { it.second }
                    .thenByDescending { nodes[it.first].box.bottom }
                    .thenBy { kotlin.math.abs(nodes[it.first].box.centerX - mid) },
            )
            ?.first
    }

    /** True when the in-call screen shows: a hang-up button by its view id or its label. */
    fun inCall(nodes: List<VisibleNode>): Boolean = nodes.any { n ->
        n.enabled && !n.box.isEmpty &&
            (n.viewId?.lowercase(Locale.ROOT)?.substringAfter(":id/")?.let { END_ID.containsMatchIn(it) } == true ||
                says(n.description, END_WORDS) || says(n.text, END_WORDS))
    }

    /** True when Android asks which SIM to call with: two or more choices that name a SIM. */
    fun asksForSim(nodes: List<VisibleNode>): Boolean =
        nodes.count { n -> listOfNotNull(n.text, n.description).any { SIM.containsMatchIn(it) } } >= 2

    private val SIM = Regex("""\bSIM\s*\d?\b|\bSIM card\b""", RegexOption.IGNORE_CASE)

    private fun says(label: String?, words: Set<String>): Boolean {
        val t = label?.trim()?.lowercase(Locale.ROOT)?.replace(Regex("[^\\p{L}\\p{N}]+"), " ")?.trim() ?: return false
        return t.isNotEmpty() && t.length <= 24 && t in words
    }
}
