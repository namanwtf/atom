package atom.app.linked

import android.content.Context
import atom.linked.PairingCode

/** What the debug build's test provider uses to pair and inspect linked devices without a camera. */
object E2eLinked {
    suspend fun pair(context: Context, code: PairingCode): String = LinkedService.pair(context, code)

    fun allow(context: Context, group: String, on: Boolean): String {
        if (PhoneOffer.Group.of(group) == null) return "no group $group"
        LinkedStore.update(context.applicationContext) { it.allowing(group, on) }
        return "ok"
    }

    /** Forgets every computer and turns Linked devices off, with the groups back at their defaults. */
    fun clear(context: Context): String {
        LinkedStore.update(context.applicationContext) { LinkedState() }
        LinkedService.sync(context)
        return "cleared"
    }

    fun state(context: Context): String {
        val s = LinkedStore.get(context.applicationContext)
        val st = LinkedService.states.value
        return "on=${s.on} allowed=${s.allowed.sorted().joinToString("+")} " +
            s.computers.joinToString(" ") { "${it.name.replace(' ', '_')}:${st[it.fingerprint] ?: "none"}" }
    }
}
