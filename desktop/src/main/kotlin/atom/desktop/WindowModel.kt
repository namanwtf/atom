package atom.desktop

import atom.core.tool.Tool
import atom.core.tool.ToolContext
import atom.linked.Fingerprints
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.updateAndGet
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File

/**
 * What the computer app's window shows and does, apart from drawing it: the linked phones and which one is
 * connected, pairing by QR code, the chat with ATOM (through the user's own AI and the phone's tools), and the
 * phone's questions before risky steps, which wait for the user's answer in the window.
 */
class WindowModel(
    private val home: File,
    private val book: PhoneBook,
    private val hub: Hub,
    private val scope: CoroutineScope,
    /** What the phone may use on this computer; null hides the switches (a window without its own settings). */
    private val sharingStore: SharingStore? = null,
    /** This computer's own tools for its chat (files, opening, terminal); asked about in the window first. */
    private val ownTools: () -> List<Tool> = { emptyList() },
    /** Offline AI through Ollama on this computer; tests pass one pointed elsewhere. */
    private val localAi: LocalAi = LocalAi(),
    /** Finds what may keep a phone from reaching this computer (firewall, VPN); tests pass one with fake answers. */
    private val netChecker: NetChecker = NetChecker(),
    /** Starts ATOM Live (the chat's Live button); null hides the button. */
    val startLive: (() -> Unit)? = null,
    /** Makes the chat for a chosen AI; tests pass a scripted one. */
    private val makeChat: (DesktopAi, suspend () -> List<Tool>, String) -> Chat = { ai, tools, phone ->
        val c = DesktopChat(ai.engine(), ai.model, tools, phone, hub.name, earlier = ChatLog.earlier(home))
        Chat { text, ctx, onStep -> c.send(text, ctx, onStep = onStep) }
    },
) {
    fun interface Chat {
        suspend fun send(text: String, ctx: ToolContext, onStep: (String) -> Unit): String
    }

    data class Line(val who: Who, val text: String)
    enum class Who { You, Atom, Step, Note }

    data class Question(val action: String, internal val answer: CompletableDeferred<Boolean>)

    data class State(
        val phones: List<PhoneBook.Phone> = emptyList(),
        /** Names of the phones connected now. */
        val connected: List<String> = emptyList(),
        /** The pairing code being shown, or null. */
        val pairingCode: String? = null,
        val pairingNote: String? = null,
        val ai: DesktopAi? = null,
        val lines: List<Line> = emptyList(),
        val working: Boolean = false,
        val question: Question? = null,
        /** What the linked phone may use on this computer. */
        val sharing: Sharing? = null,
        /** Setting up offline AI: what is happening now, or null. */
        val offline: String? = null,
        /** What may keep a phone from reaching this computer, checked when a code is shown; null before the first check. */
        val netCheck: NetCheck? = null,
        /** A fix for [netCheck] is running (the system is asking for the password). */
        val fixing: Boolean = false,
        /** The first-run steps (link a phone, choose an AI) were finished or skipped once. */
        val setupSeen: Boolean = false,
    )

    private val _state = MutableStateFlow(
        State(
            phones = book.all(), ai = DesktopAi.load(home), sharing = sharingStore?.get(), setupSeen = File(home, SETUP_SEEN).exists(),
            lines = ChatLog.load(home).mapNotNull { e -> runCatching { Line(Who.valueOf(e.who), e.text) }.getOrNull() },
        ),
    )
    val state: StateFlow<State> = _state.asStateFlow()

    private var chat: Chat? = null
    private var pairing: Job? = null

    val computerName: String get() = hub.name
    val shortKey: String get() = Fingerprints.short(hub.fingerprint)

    init {
        hub.onSetup = { phone, setup -> takeSetup(phone, setup) }
        scope.launch {
            hub.live.collect { peers ->
                // Named as in the phone list (the link is keyed by the phone's key), so the list can show which one it is.
                val names = peers.filterValues { !it.closed }.map { (hex, peer) -> book.all().firstOrNull { it.fingerprint == hex }?.name ?: peer.peerName ?: "Phone" }
                _state.update { s -> s.copy(connected = names.distinct()) }
            }
        }
    }

    /** Saves what the phone may use here; the phone sees the change on its next task. */
    fun setSharing(s: Sharing) {
        val store = sharingStore ?: return
        // Changing files needs seeing them.
        val fixed = if (!s.files) s.copy(changeFiles = false) else s
        store.set(fixed)
        _state.update { it.copy(sharing = fixed) }
    }

    /** Shows a new pairing code for [validMs]; the phone list updates once a phone scans it. */
    fun startPairing(host: String? = null, validMs: Long = PAIRING_MS) {
        val all = if (host != null) listOf(host) else Hub.localAddresses()
        startPairingAt(all, validMs)
    }

    private fun startPairingAt(addresses: List<String>, validMs: Long) {
        val host = addresses.firstOrNull()
        if (host == null) {
            _state.update { it.copy(pairingNote = "This computer has no network address. Connect it to the same Wi-Fi as the phone.") }
            return
        }
        pairing?.cancel()
        val (code, paired) = hub.openPairing(host, validMs, addresses.drop(1))
        _state.update { it.copy(pairingCode = code.encode(), pairingNote = null) }
        checkNetwork()
        pairing = scope.launch {
            val device = withTimeoutOrNull(validMs) { paired.await() }
            _state.update {
                it.copy(
                    pairingCode = null,
                    phones = book.all(),
                    pairingNote = when {
                        device == null -> "The code ran out. Make a new one to try again."
                        // The phone could not get in, so this computer dialled it: say so, the firewall may still be on.
                        hub.pairedByDialling -> "Paired with ${device.name}. This computer reached the phone itself."
                        else -> "Paired with ${device.name}."
                    },
                )
            }
        }
    }

    /** Looks again for what may keep a phone out (firewall, VPN) and shows it next to the code. */
    fun checkNetwork() {
        scope.launch {
            val found = withContext(Dispatchers.IO) { runCatching { netChecker.check() }.getOrNull() } ?: return@launch
            _state.update { it.copy(netCheck = found) }
        }
    }

    /** Runs [fix] (the system asks for the password), says what happened and checks again. */
    fun fixNetwork(fix: NetCheck.Fix) {
        if (_state.value.fixing) return
        _state.update { it.copy(fixing = true) }
        scope.launch {
            val said = withContext(Dispatchers.IO) { runCatching { netChecker.fix(fix) }.getOrElse { "The change did not work: ${it.message}" } }
            val found = withContext(Dispatchers.IO) { runCatching { netChecker.check() }.getOrNull() }
            _state.update { it.copy(fixing = false, pairingNote = said, netCheck = found ?: it.netCheck) }
        }
    }

    fun cancelPairing() {
        pairing?.cancel()
        hub.closePairing()
        _state.update { it.copy(pairingCode = null, pairingNote = null) }
    }

    fun forget(name: String) {
        book.remove(name)
        _state.update { it.copy(phones = book.all()) }
    }

    /** A linked phone's AI setup: becomes this computer's AI for chat, with a line in the chat saying so. */
    internal fun takeSetup(phone: String, setup: atom.linked.LinkSetup): String {
        val applied = DesktopAi.applySetup(home, phone, setup)
        if (applied.ai != null) {
            chat = null
            _state.update { it.copy(ai = applied.ai) }
        }
        note(applied.note)
        return applied.note
    }

    /**
     * Switches chat to offline AI on this computer: uses a model Ollama already has, or downloads [LocalAi.DEFAULT_MODEL]
     * with progress. Without Ollama, says where to get it.
     */
    fun useOffline() {
        if (_state.value.offline != null) return
        _state.update { it.copy(offline = "Looking for offline AI on this computer…") }
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                val models = localAi.models()
                    ?: return@withContext "To use AI without internet here, install Ollama from ${LocalAi.DOWNLOAD_PAGE}, open it, then press Offline AI again."
                val model = models.firstOrNull { it == LocalAi.DEFAULT_MODEL } ?: models.firstOrNull { it.startsWith("qwen3") }
                    ?: LocalAi.DEFAULT_MODEL.also { m ->
                        var shown = -1
                        localAi.pull(m) { f ->
                            val pct = (f * 100).toInt().coerceIn(0, 100)
                            if (pct != shown) {
                                shown = pct
                                _state.update { it.copy(offline = "Downloading $m for offline use: $pct%") }
                            }
                        }?.let { problem -> return@withContext problem }
                    }
                val ai = localAi.ai(model)
                DesktopAi.save(home, ai)
                chat = null
                _state.update { it.copy(ai = ai) }
                "Offline AI ready: $model. Chats now stay on this computer."
            }
            _state.update { it.copy(offline = null) }
            note(result)
        }
    }

    /** Switches to another AI the phone shared ("Copy my AI setup"). */
    fun useShared(id: String) {
        val ai = _state.value.ai?.switchTo(id) ?: return
        if (ai === _state.value.ai) return
        DesktopAi.save(home, ai)
        chat = null
        _state.update { it.copy(ai = ai) }
        note("Now using ${ai.label}, ${ai.model.ifBlank { "its usual model" }}.")
    }

    /** Saves the AI for chat; the key stays in ATOM's folder on this computer. */
    fun saveAi(providerId: String, model: String, key: String): String? {
        val provider = atom.llm.cloud.Providers.byId(providerId) ?: return "ATOM does not know that AI provider."
        if (key.isBlank()) return "Paste the key from your AI provider."
        val ai = DesktopAi(provider.id, model.ifBlank { provider.defaultModel }, key.trim())
        DesktopAi.save(home, ai)
        chat = null
        _state.update { it.copy(ai = ai) }
        return null
    }

    /** Sends [text] to ATOM; the answer, and each step on the phone, appear as lines. */
    fun send(text: String) {
        val message = text.trim()
        if (message.isEmpty() || _state.value.working) return
        val ai = _state.value.ai
        if (ai == null) {
            note("Choose an AI first (the AI button), so ATOM can answer here.")
            return
        }
        add(Line(Who.You, message))
        _state.update { it.copy(working = true) }
        scope.launch {
            val reply = runCatching { chatFor(ai).send(message, context) { step -> add(Line(Who.Step, step)) } }
            reply.onSuccess { add(Line(Who.Atom, it.ifBlank { "(no answer)" })) }
                .onFailure { add(Line(Who.Note, "ATOM could not answer: ${it.message ?: it::class.simpleName}")) }
            _state.update { it.copy(working = false) }
        }
    }

    /** The user's answer to the phone's question shown in the window. */
    fun answer(yes: Boolean) {
        val q = _state.value.question ?: return
        _state.update { it.copy(question = null) }
        q.answer.complete(yes)
    }

    private fun chatFor(ai: DesktopAi): Chat =
        chat ?: makeChat(ai, { ownTools() + phoneTools() }, _state.value.connected.firstOrNull() ?: "phone").also { chat = it }

    private var tools: List<Tool> = emptyList()
    private var toolsFrom: Any? = null

    private suspend fun phoneTools(): List<Tool> {
        val peer = hub.phone(timeoutMs = 2_000)?.second ?: return emptyList()
        if (toolsFrom !== peer) {
            tools = peer.remoteTools("")
            toolsFrom = peer
        }
        return tools
    }

    private val context = object : ToolContext {
        override val taskId = "desktop-window"
        override suspend fun confirm(action: String): Boolean {
            val q = Question(action, CompletableDeferred())
            _state.update { it.copy(question = q) }
            val yes = withTimeoutOrNull(QUESTION_MS) { q.answer.await() } ?: false
            _state.update { if (it.question === q) it.copy(question = null) else it }
            return yes
        }
    }

    private fun note(text: String) = add(Line(Who.Note, text))

    private fun add(line: Line) {
        val lines = _state.updateAndGet { it.copy(lines = (it.lines + line).takeLast(ChatLog.MAX)) }.lines
        ChatLog.save(home, lines.map { ChatLog.Entry(it.who.name, it.text) })
    }

    /** Remembers that the first-run steps were done or skipped, so they do not show again. */
    fun finishSetup() {
        runCatching { home.mkdirs(); File(home, SETUP_SEEN).writeText("") }
        _state.update { it.copy(setupSeen = true) }
    }

    /** Starts a new chat: the kept one is deleted and ATOM forgets what was said in it. */
    fun newChat() {
        if (_state.value.working) return
        ChatLog.clear(home)
        chat = null
        _state.update { it.copy(lines = emptyList()) }
    }

    companion object {
        const val PAIRING_MS = 5 * 60_000L
        const val QUESTION_MS = 5 * 60_000L
        private const val SETUP_SEEN = "setup-seen"
    }
}
