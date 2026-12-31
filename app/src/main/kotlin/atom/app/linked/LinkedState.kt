package atom.app.linked

import atom.core.tool.Risk
import atom.core.tool.Tool
import atom.linked.Fingerprints
import atom.linked.LinkedDevice
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/** A computer this phone is linked with: where it was last reached and the key saved at pairing. */
@Serializable
internal data class Computer(
    val name: String,
    /** The computer's certificate fingerprint, hex. */
    val fingerprint: String,
    val host: String,
    val port: Int,
    val pairedAt: Long,
    val lastSeen: Long = 0,
) {
    fun device(): LinkedDevice? = Fingerprints.fromHex(fingerprint)?.let { LinkedDevice(name, it) }
}

/** Settings > Linked devices, kept sealed at rest ([LinkedStore]). */
@Serializable
internal data class LinkedState(
    /** The one switch: while off, the phone neither connects nor answers. */
    val on: Boolean = false,
    val computers: List<Computer> = emptyList(),
    /** The [PhoneOffer.Group] ids a linked computer may use. */
    val allowed: Set<String> = PhoneOffer.DEFAULT_ON,
) {
    fun with(c: Computer): LinkedState = copy(on = true, computers = computers.filterNot { it.fingerprint == c.fingerprint } + c)

    fun without(fingerprint: String): LinkedState = copy(computers = computers.filterNot { it.fingerprint == fingerprint })

    fun allowing(group: String, allow: Boolean): LinkedState = copy(allowed = if (allow) allowed + group else allowed - group)
}

/**
 * What a linked computer may use on this phone (docs/V5.md, decision 6). Tools that drive the screen (sending a text,
 * placing a call, using an app) are never offered one by one: they run inside a whole phone task ([Group.TASKS]), so
 * the phone's own agent keeps phone control, its checks and its stop before paying, deleting or posting.
 */
internal object PhoneOffer {
    enum class Group(val id: String, val tools: Set<String>, val onByDefault: Boolean) {
        NOTIFICATIONS("notifications", setOf("notifications_current", "notification_history"), true),
        SETTINGS(
            "settings",
            setOf("device_status", "set_volume", "set_sound_mode", "set_do_not_disturb", "set_dark_mode", "set_brightness", "set_alarm", "set_timer", "media_control"),
            true,
        ),
        PERSONAL(
            "personal",
            setOf("sms_search", "call_log_search", "contacts_search", "calendar_read", "calendar_search"),
            false,
        ),
        TASKS("tasks", setOf(PhoneTaskTool.NAME), false),
        /** What the phone remembers about the user (its memory and, when linked, Engram), so one memory serves both. */
        MEMORY(
            "memory",
            setOf("memory_read", "memory_append", "engram_search", "engram_get", "engram_upcoming", "engram_routines", "engram_remember", "engram_save"),
            false,
        ),
        ;

        companion object {
            fun of(id: String): Group? = entries.firstOrNull { it.id == id }
        }
    }

    val DEFAULT_ON: Set<String> = Group.entries.filter { it.onByDefault }.map { it.id }.toSet()

    /**
     * Tools that add to the phone's memory: from a linked computer each call asks the user first (the question goes to
     * the computer, where the user is), so text the computer's AI read somewhere cannot slip into memory unseen.
     * Rewriting or clearing memory is never offered.
     */
    val ASK_FIRST: Map<String, String> = mapOf("memory_append" to "text", "engram_remember" to "fact", "engram_save" to "text")

    /** The tools of [all] that [allowed] groups offer; a tool that drives the screen is left out whatever its group. */
    fun select(all: List<Tool>, allowed: Set<String>): List<Tool> {
        val names = allowed.mapNotNull(Group::of).flatMap { it.tools }.toSet()
        return all.filter { it.spec.name in names && (it.spec.name == PhoneTaskTool.NAME || !it.usesPhoneUi) }
            .distinctBy { it.spec.name }
            .map { t -> ASK_FIRST[t.spec.name]?.let { AsksFirst(t, it) } ?: t }
    }

    /** [inner], asked about on every call: "Save to the phone's memory: ...". */
    private class AsksFirst(private val inner: Tool, private val field: String) : Tool by inner {
        override fun riskFor(args: JsonObject): Risk = Risk.Sensitive

        override suspend fun approvalText(args: JsonObject): String {
            val what = (args[field] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
            return "Save to the phone's memory: \"${if (what.length > MAX_SHOWN) what.take(MAX_SHOWN) + "…" else what}\""
        }
    }

    private const val MAX_SHOWN = 2_000
}
