package atom.app.linked

import atom.core.llm.ToolSpec
import atom.core.tool.Risk
import atom.core.tool.Tool
import atom.core.tool.ToolContext
import atom.core.tool.ToolResult
import atom.core.tool.schema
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
     * Rewriting or clearing memory is never offered; forgetting one exact line is ([FORGET], asked first the same way).
     */
    val ASK_FIRST: Map<String, String> = mapOf("memory_append" to "text", "engram_remember" to "fact", "engram_save" to "text")

    /** Forgets one line of the phone's memory, for the computer's Memory page; made from memory_update. */
    const val FORGET = "memory_forget"

    /** The tools of [all] that [allowed] groups offer; a tool that drives the screen is left out whatever its group. */
    fun select(all: List<Tool>, allowed: Set<String>): List<Tool> {
        val names = allowed.mapNotNull(Group::of).flatMap { it.tools }.toSet()
        val offered = all.filter { it.spec.name in names && (it.spec.name == PhoneTaskTool.NAME || !it.usesPhoneUi) }
            .distinctBy { it.spec.name }
            .map { t -> ASK_FIRST[t.spec.name]?.let { AsksFirst(t, it) } ?: t }
        val update = all.firstOrNull { it.spec.name == "memory_update" }
        return if (Group.MEMORY.id in allowed && update != null) offered + ForgetsOne { a, ctx -> update.run(a, ctx) } else offered
    }

    /**
     * memory_update narrowed to taking one exact line out, asked about on every call: "Forget from the phone's
     * memory: ...". It can only remove a line that is there, never write anything. Not a wrapper: it is its own tool
     * and gets memory_update's run only.
     */
    private class ForgetsOne(private val update: suspend (JsonObject, ToolContext) -> ToolResult) : Tool {
        override val spec = ToolSpec(
            FORGET,
            "Forget one thing the phone's memory keeps about the user: give one exact line as memory_read shows it. " +
                "Asks the user first.",
            schema { string("text", "The exact line to forget, e.g. \"- Prefers metric units\"", required = true) },
        )
        override val risk = Risk.Sensitive

        override suspend fun approvalText(args: JsonObject): String {
            val what = (args["text"] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
            return "Forget from the phone's memory: \"${if (what.length > MAX_SHOWN) what.take(MAX_SHOWN) + "…" else what}\""
        }

        override suspend fun run(args: JsonObject, ctx: ToolContext): ToolResult {
            val line = (args["text"] as? JsonPrimitive)?.contentOrNull?.trimEnd('\r').orEmpty()
            if (line.isBlank() || '\n' in line) return ToolResult("Give one line to forget.", isError = true, sensitive = true)
            // The line with its line break first, so no empty line is left behind; the last line has none.
            val whole = update(edit(line + "\n"), ctx)
            if (!whole.isError) return ToolResult("Forgotten.", sensitive = true)
            val last = update(edit(line), ctx)
            return if (last.isError) last else ToolResult("Forgotten.", sensitive = true)
        }

        private fun edit(old: String) = JsonObject(mapOf("old_text" to JsonPrimitive(old), "new_text" to JsonPrimitive("")))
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
