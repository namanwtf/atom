package atom.desktop

import atom.core.agent.Agent
import atom.core.agent.AgentConfig
import atom.core.agent.AgentEvent
import atom.core.llm.ChatMessage
import atom.core.llm.LlmEngine
import atom.core.tool.Tool
import atom.core.tool.ToolContext
import atom.core.tool.ToolRegistry
import atom.llm.cloud.CloudEngines
import atom.llm.cloud.Providers
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.nio.file.Files
import java.nio.file.attribute.PosixFilePermissions

/** The AI this computer uses for chat: a provider from ATOM's list, its model and the user's key, in ATOM's folder. */
@Serializable
data class DesktopAi(val provider: String, val model: String, val key: String) {
    override fun toString() = "DesktopAi(provider=$provider, model=$model)"

    fun engine(): LlmEngine {
        val p = Providers.byId(provider) ?: error("ATOM does not know the provider $provider")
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
) {
    private val history = mutableListOf<ChatMessage>()

    /** Sends [text]; streams the answer to [onText] and each phone step to [onStep]; returns the full answer. */
    suspend fun send(text: String, ctx: ToolContext, onText: (String) -> Unit = {}, onStep: (String) -> Unit = {}): String {
        val offered = tools()
        val agent = Agent(engine, ToolRegistry(offered), AgentConfig(model = model, systemPrompt = prompt(offered), maxSteps = 20, maxOutputTokens = 4096))
        val turn = history + ChatMessage.user(text)
        var answer = ""
        agent.run(turn, ctx).collect { e ->
            when (e) {
                is AgentEvent.Text -> onText(e.delta)
                is AgentEvent.ToolStarted -> onStep(e.call.name)
                is AgentEvent.Done -> {
                    history += ChatMessage.user(text)
                    history += e.newMessages
                    answer = e.finalText
                }
                is AgentEvent.Failed -> {
                    history += ChatMessage.user(text)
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
        if (offered.any { it.spec.name == "phone_task" }) {
            append("For anything that needs the phone's apps, such as texting or calling someone, use phone_task with the user's request in plain words; the phone's own ATOM does it. ")
        }
        if (offered.any { it.spec.name == "memory_read" || it.spec.name == "engram_search" }) {
            append("The user's memory is on the phone: before answering about the user themselves (their preferences, the people in their life, their plans), ")
            append("look it up with memory_read or engram_search. When the user tells you something worth keeping, save it with memory_append or engram_remember; the user is asked first. ")
        }
        if (offered.none { !it.spec.name.startsWith("computer_") }) {
            append("The phone offers no tools right now; say so if the user asks for something on the phone. ")
        }
        append("The user chooses on the phone what this computer may use; if a tool is missing, say it can be switched on in ATOM on the phone, Settings > Linked devices. ")
        append("Never claim something was done on the phone unless a tool result says so. Answer briefly, in the user's language.")
    }
}
