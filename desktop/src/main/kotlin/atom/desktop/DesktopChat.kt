package atom.desktop

import atom.core.agent.Agent
import atom.core.agent.AgentConfig
import atom.core.agent.AgentEvent
import atom.core.llm.ChatMessage
import atom.core.llm.LlmEngine
import atom.core.llm.Role
import atom.core.tool.Tool
import atom.core.tool.ToolContext
import atom.core.tool.ToolRegistry
import atom.linked.LinkSetup
import atom.linked.SetupProvider
import atom.llm.cloud.CloudEngines
import atom.llm.cloud.Provider
import atom.llm.cloud.Providers
import atom.llm.cloud.Wire
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.nio.file.Files
import java.nio.file.attribute.PosixFilePermissions

/**
 * The AI this computer uses for chat: a provider, its model and the user's key, in ATOM's folder (readable only by
 * this user). Chosen in the window, or copied from the phone ("Copy my AI setup"), in which case the provider is
 * described in full ([baseUrl], [wire]) so a provider the phone added by hand works here too. [others] are the phone's
 * other providers with a key, kept for switching.
 */
@Serializable
data class DesktopAi(
    val provider: String,
    val model: String,
    val key: String,
    val name: String = "",
    val baseUrl: String = "",
    val wire: String = "",
    val family: String = "",
    val fromPhone: String? = null,
    val others: List<SetupProvider> = emptyList(),
) {
    override fun toString() = "DesktopAi(provider=$provider, model=$model, fromPhone=$fromPhone)"

    /** The provider's name for people. */
    val label: String get() = name.ifBlank { Providers.byId(provider)?.displayName ?: provider }

    /** The providers to offer for switching: this one first, then the phone's others. */
    fun shared(): List<SetupProvider> =
        if (fromPhone == null) emptyList()
        else listOf(SetupProvider(provider, label, wire, baseUrl, family, model, key)) + others

    /**
     * Switches to the phone's provider [id], keeping the current one among [others] so the person can switch back.
     * Null when the phone did not share [id].
     */
    fun switchTo(id: String): DesktopAi? {
        if (id == provider) return this
        val pick = others.firstOrNull { it.id == id } ?: return null
        val now = SetupProvider(provider, label, wire, baseUrl, family, model, key)
        return copy(
            provider = pick.id, model = pick.model, key = pick.key, name = pick.name, baseUrl = pick.baseUrl,
            wire = pick.wire, family = pick.family,
            others = listOf(now) + others.filter { it.id != id },
        )
    }

    fun engine(): LlmEngine {
        val wired = runCatching { Wire.valueOf(wire) }.getOrNull()
        val p = if (baseUrl.isNotBlank() && wired != null) {
            Provider(provider, label, wired, baseUrl.trimEnd('/'), model, keyHelpUrl = null, supportsModelList = true, family = family.ifBlank { provider })
        } else {
            Providers.byId(provider) ?: error("ATOM does not know the provider $provider")
        }
        return CloudEngines.create(p, key, model.ifBlank { p.defaultModel })
    }

    companion object {
        private const val FILE = "ai.json"
        private val json = Json { ignoreUnknownKeys = true }

        fun load(home: File): DesktopAi? = runCatching { json.decodeFromString(serializer(), File(home, FILE).readText()) }.getOrNull()

        fun save(home: File, ai: DesktopAi) {
            home.mkdirs()
            val f = File(home, FILE)
            f.writeText("")
            runCatching { Files.setPosixFilePermissions(f.toPath(), PosixFilePermissions.fromString("rw-------")) }
            f.writeText(json.encodeToString(serializer(), ai))
        }

        /** What a phone's AI setup becomes here, and what to tell the person; null [ai] when there is nothing to use. */
        class Applied(val ai: DesktopAi?, val note: String)

        /**
         * Turns [setup] from [phone] into this computer's AI: the phone's chosen one, or, when the phone answers with
         * its offline model, the first of its other providers with a key. Saves it in [home].
         */
        fun applySetup(home: File, phone: String, setup: LinkSetup): Applied {
            val usable = { p: SetupProvider -> p.key.isNotBlank() && runCatching { Wire.valueOf(p.wire) }.isSuccess }
            val pick = setup.chosen?.takeIf(usable) ?: setup.others.firstOrNull(usable)
                ?: return Applied(
                    null,
                    if (setup.offlineModel != null) {
                        "$phone uses its offline model and has no online AI key to copy. Choose an AI here with the AI button."
                    } else {
                        "$phone has no AI key to copy. Choose an AI here with the AI button."
                    },
                )
            val ai = DesktopAi(
                provider = pick.id, model = pick.model, key = pick.key, name = pick.name, baseUrl = pick.baseUrl,
                wire = pick.wire, family = pick.family, fromPhone = phone,
                others = setup.others.filter { usable(it) && it.id != pick.id },
            )
            save(home, ai)
            val model = pick.model.ifBlank { "its usual model" }
            val note = if (setup.chosen != null && pick === setup.chosen) {
                "Set up from $phone: ${ai.label}, $model."
            } else {
                "$phone uses its offline model (${setup.offlineModel ?: "on the phone"}); this computer uses ${ai.label}, $model, from the phone's keys."
            }
            return Applied(ai, note)
        }
    }
}

/**
 * A conversation on the computer whose AI can use the phone's tools. Questions before risky steps go through [ctx]
 * (the terminal), and the phone asks again for its own risky steps the same way.
 */
class DesktopChat(
    private val engine: LlmEngine,
    private val model: String,
    private val tools: suspend () -> List<Tool>,
    private val phoneName: String,
    private val computerName: String,
    /** The kept chat's last turns (from the user, text), so a reopened window carries on. */
    earlier: List<Pair<Boolean, String>> = emptyList(),
) {
    private val history = earlier.map { (fromUser, text) -> if (fromUser) ChatMessage.user(text) else ChatMessage.assistant(text) }.toMutableList()

    /**
     * Sends [text] with the [files] the user attached; streams the answer to [onText] and each phone step to
     * [onStep]; returns the full answer.
     */
    suspend fun send(
        text: String,
        ctx: ToolContext,
        onText: (String) -> Unit = {},
        onStep: (String) -> Unit = {},
        files: List<ChatFile> = emptyList(),
    ): String {
        val offered = tools()
        val agent = Agent(engine, ToolRegistry(offered), AgentConfig(model = model, systemPrompt = prompt(offered), maxSteps = 20, maxOutputTokens = 4096))
        val asked = ChatMessage(Role.User, ChatFiles.parts(text, files, vision = runCatching { engine.capabilities.vision }.getOrDefault(false)))
        val turn = history + asked
        var answer = ""
        agent.run(turn, ctx).collect { e ->
            when (e) {
                is AgentEvent.Text -> onText(e.delta)
                is AgentEvent.ToolStarted -> onStep(e.call.name)
                is AgentEvent.Done -> {
                    history += asked
                    history += e.newMessages
                    answer = e.finalText
                }
                is AgentEvent.Failed -> {
                    history += asked
                    history += e.newMessages
                    answer = "Sorry, that did not work: ${e.message}"
                }
                else -> Unit
            }
        }
        return answer
    }

    private fun prompt(offered: List<Tool>): String = buildString {
        append("You are ATOM, the user's assistant, running on their computer ($computerName) and linked to their phone ($phoneName). ")
        if (offered.any { it.spec.name.startsWith("computer_") }) {
            append("Tools named computer_ run here on this computer: its files in Documents, Downloads and Desktop, opening ")
            append("a link or file, and its terminal; the user is asked before a command runs or a file is replaced. ")
            append("The other tools run on the phone. Use them when the user asks about the phone or wants something done on it; ")
        } else {
            append("Your tools run on the phone. Use them when the user asks about the phone or wants something done on it; ")
        }
        append("otherwise just answer. ")
        if (offered.any { it.spec.name == "computer_task_create" }) {
            append("For a reminder or a job at a time or on a repeat that the user asks for here (\"remind me at 6pm\", \"every morning tell me the news\"), ")
            append("use computer_task_create; it runs while ATOM is open on this computer. If they want it on the phone instead, use phone_task if you have it. ")
        }
        if (offered.any { it.spec.name == "phone_task" }) {
            append("For anything that needs the phone's apps, such as texting or calling someone, use phone_task with the user's request in plain words; the phone's own ATOM does it. ")
        }
        if (offered.any { it.spec.name == "memory_read" || it.spec.name == "engram_search" }) {
            append("The user's memory is on the phone: before answering about the user themselves (their preferences, the people in their life, their plans), ")
            append("look it up with memory_read or engram_search. When the user tells you something worth keeping, save it with memory_append or engram_remember; the user is asked first. ")
            if (offered.any { it.spec.name == "memory_forget" }) append("When they ask you to forget something, use memory_forget with the exact line from memory_read. ")
        }
        if (offered.none { !it.spec.name.startsWith("computer_") }) {
            append("The phone offers no tools right now; say so if the user asks for something on the phone. ")
        }
        append("The user chooses on the phone what this computer may use; if a tool is missing, say it can be switched on in ATOM on the phone, Settings > Linked devices. ")
        append("Never claim something was done on the phone unless a tool result says so. Answer briefly, in the user's language.")
    }
}
