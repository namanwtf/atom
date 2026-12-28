package atom.automation

import atom.core.tool.Risk

/** Which family a tool belongs to, as far as a task's [Capability] set is concerned. */
enum class ToolFamily {
    Web,
    DeviceRead,
    DeviceControl,
    Terminal,
    Mcp,
    AppUi,

    /** The run's own helpers: memory, skills, subagents, history search, giving phone control back. */
    Assistant,

    /**
     * Creating, changing or deleting scheduled tasks and automations. No capability opens it: a capability-limited
     * run could otherwise create a new task with wider capabilities than its own.
     */
    Automation,
}

/** Where the app gathered a tool from. Lets the classifier tell a web "read" from a device "read". */
enum class ToolOrigin { Device, Linux, Web, Extend, Other }

/**
 * Maps a scheduled task's (or an automation agent step's) capabilities to the tools its run may see. Applied to
 * the real tool set before the run starts, so a tool outside the allowed families is not offered to the model at
 * all. An empty capability set is "Chat only": no tools whatsoever.
 */
object CapabilityTools {
    /** Families a capability set opens. The assistant helpers come with any non-empty set. */
    fun families(capabilities: Set<Capability>): Set<ToolFamily> {
        if (capabilities.isEmpty()) return emptySet()
        val out = mutableSetOf(ToolFamily.Assistant)
        capabilities.forEach { c ->
            out += when (c) {
                Capability.Web -> ToolFamily.Web
                Capability.DeviceRead -> ToolFamily.DeviceRead
                Capability.DeviceControl -> ToolFamily.DeviceControl
                Capability.Terminal -> ToolFamily.Terminal
                Capability.Mcp -> ToolFamily.Mcp
                Capability.AppUi -> ToolFamily.AppUi
            }
        }
        return out
    }

    fun allows(capabilities: Set<Capability>, family: ToolFamily): Boolean = family in families(capabilities)

    /**
     * Whether the model provider may search the web itself (Gemini Google Search, OpenAI web_search) during a run
     * limited to [capabilities]; null means an unrestricted run.
     */
    fun allowsHostedSearch(capabilities: Set<Capability>?): Boolean = capabilities == null || Capability.Web in capabilities

    /**
     * The one place that decides whether a run's model calls may use provider-hosted search: the run's
     * [capabilities] must include the web, the `web_search` tool must be on in the Tool list
     * ([webSearchToolOn]) and "Web search and reading" must be on in Settings ([webEnabled]). Calls outside a run
     * (titles, compaction, dictation, model tests) never search.
     */
    fun hostedSearch(capabilities: Set<Capability>?, webSearchToolOn: Boolean, webEnabled: Boolean): Boolean =
        allowsHostedSearch(capabilities) && webSearchToolOn && webEnabled

    /**
     * The family of one tool. [description] is only used to recognise MCP tools ("[MCP · server] ..."); tools that
     * drive the phone UI are always [ToolFamily.AppUi], whatever module they come from.
     */
    fun classify(name: String, description: String, origin: ToolOrigin, risk: Risk, usesPhoneUi: Boolean): ToolFamily {
        if (usesPhoneUi) return ToolFamily.AppUi
        if (description.startsWith(MCP_MARK)) return ToolFamily.Mcp
        if (AUTOMATION_PREFIXES.any { name.startsWith(it) }) return ToolFamily.Automation
        if (name in ASSISTANT_NAMES) return ToolFamily.Assistant
        if (isTerminal(name)) return ToolFamily.Terminal
        // Writing, deleting and creating a site's files changes local storage, like the file tools: never a "Web"
        // capability. Reading and listing a site, and showing its preview, stay with the web tools.
        if (name in SITE_WRITES) return ToolFamily.Terminal
        // The linked computer's files, terminal and opening links there: a whole other machine, so the strongest family.
        if (name.startsWith("computer_")) return ToolFamily.Terminal
        // The camera hands the user a viewfinder and reads one photo: a look at the phone's surroundings, not the web.
        if (name == "take_photo") return ToolFamily.DeviceRead
        return when (origin) {
            ToolOrigin.Linux -> ToolFamily.Terminal
            ToolOrigin.Web -> ToolFamily.Web
            ToolOrigin.Extend -> if (name in NETWORK_EXTEND) ToolFamily.Web else ToolFamily.Assistant
            ToolOrigin.Device, ToolOrigin.Other -> if (risk == Risk.Read) ToolFamily.DeviceRead else ToolFamily.DeviceControl
        }
    }

    /** Keeps the items whose family [capabilities] allows. */
    fun <T> filter(items: List<T>, capabilities: Set<Capability>, familyOf: (T) -> ToolFamily): List<T> {
        val open = families(capabilities)
        if (open.isEmpty()) return emptyList()
        return items.filter { familyOf(it) in open }
    }

    private fun isTerminal(name: String): Boolean =
        name == "shell" || name == "view_image" || TERMINAL_PREFIXES.any { name.startsWith(it) }

    private const val MCP_MARK = "[MCP"
    private val AUTOMATION_PREFIXES = listOf("scheduled_task_", "automation_")
    private val TERMINAL_PREFIXES = listOf("terminal_", "file_", "linux_")
    private val ASSISTANT_NAMES = setOf("history_search", "search_history", "release_phone_control")
    private val SITE_WRITES = setOf("site_create", "site_write", "site_delete_file")

    /** Extend tools that reach the network. */
    private val NETWORK_EXTEND = setOf("skill_install_github")
}
