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
    /** Shows a reminder or a finished task in the system's notifications. */
    private val notify: (title: String, text: String) -> Unit = { t, x -> Notify.show(t, x) },
    /** Speaking a message into the chat box (the microphone button); tests pass one with a fake microphone. */
    val voice: ChatVoice = ChatVoice(scope),
    /** Makes the chat a scheduled task runs in (fresh, without the window's chat); tests pass a scripted one. */
    private val makeTaskChat: (DesktopAi, suspend () -> List<Tool>, String) -> Chat = { ai, tools, phone ->
        val c = DesktopChat(ai.engine(), ai.model, tools, phone, hub.name)
        Chat { text, ctx, onStep -> c.send(text, ctx, onStep = onStep) }
    },
    /** Makes the chat for a chosen AI; tests pass a scripted one. */
    private val makeChat: (DesktopAi, suspend () -> List<Tool>, String) -> Chat = { ai, tools, phone ->
        val c = DesktopChat(ai.engine(), ai.model, tools, phone, hub.name, earlier = ChatLog.earlier(home))
        object : Chat {
            override suspend fun send(text: String, ctx: ToolContext, onStep: (String) -> Unit) = c.send(text, ctx, onStep = onStep)
            override suspend fun send(text: String, files: List<ChatFile>, ctx: ToolContext, onStep: (String) -> Unit) =
                c.send(text, ctx, onStep = onStep, files = files)
        }
    },
) {
    fun interface Chat {
        suspend fun send(text: String, ctx: ToolContext, onStep: (String) -> Unit): String

        /** With the files the user attached; a chat that takes words only gets them described. */
        suspend fun send(text: String, files: List<ChatFile>, ctx: ToolContext, onStep: (String) -> Unit): String =
            send(ChatFiles.describe(text, files), ctx, onStep)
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
        /** Files and pictures waiting to go with the next message. */
        val files: List<ChatFile> = emptyList(),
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
        /** This computer's scheduled tasks and reminders, and which are running now. */
        val tasks: List<DesktopTask> = emptyList(),
        val runningTasks: Set<String> = emptySet(),
        /** Earlier chats, newest first. */
        val pastChats: List<PastChats.Chat> = emptyList(),
        /** What the phone remembers about the user, as the Memory page shows it. */
        val memory: MemoryView = MemoryView(),
        /** Offline AI on this computer: Ollama, its models, and a download going on. */
        val local: LocalView = LocalView(),
        /** Words put in the chat box from another place (a task to make), taken once by the chat. */
        val draft: String? = null,
        /** Asking the phone for its AI setup: what happens now, or null. */
        val aiAsk: String? = null,
        /** Words the user spoke, for the chat box to add to what is typed there; taken once by the chat. */
        val spoken: String? = null,
    )

    enum class MemoryProblem { NoPhone, Away, NotShared, Failed }

    /**
     * The Memory page: [items] once read (null before), from the phone [from]; [canForget] when the phone can forget
     * an item from here; [problem] and [note] say what is in the way or what just happened.
     */
    data class MemoryView(
        val loading: Boolean = false,
        val items: List<PhoneMemory.Item>? = null,
        val from: String? = null,
        val canForget: Boolean = false,
        val problem: MemoryProblem? = null,
        val note: String? = null,
    )

    /**
     * Offline AI: [checked] once ATOM looked for Ollama, [ollama] whether it answers, [installed] its models; while a
     * model downloads, [downloading] names it with [done] of [total] bytes in.
     */
    data class LocalView(
        val checked: Boolean = false,
        val ollama: Boolean = false,
        val installed: List<LocalAi.Installed> = emptyList(),
        val downloading: String? = null,
        val done: Long = 0,
        val total: Long = 0,
        val note: String? = null,
        val memoryGb: Long? = null,
    )

    private val _state = MutableStateFlow(
        State(
            phones = book.all(), ai = DesktopAi.load(home), sharing = sharingStore?.get(), setupSeen = File(home, SETUP_SEEN).exists(),
            lines = ChatLog.load(home).mapNotNull { e -> runCatching { Line(Who.valueOf(e.who), e.text) }.getOrNull() },
            pastChats = PastChats.all(home),
            local = LocalView(memoryGb = LocalAi.memoryGb()),
        ),
    )
    val state: StateFlow<State> = _state.asStateFlow()

    private var chat: Chat? = null
    private var pairing: Job? = null

    val computerName: String get() = hub.name
    val shortKey: String get() = Fingerprints.short(hub.fingerprint)

    /** This computer's tasks: they run while the window is open, with the window's AI and tools. */
    val tasks = DesktopTasks(home, scope, run = { runTask(it) }, remind = { title, text -> reminded(title, text) })

    init {
        _state.update { it.copy(tasks = tasks.tasks.value) }
        scope.launch { tasks.tasks.collect { t -> _state.update { it.copy(tasks = t) } } }
        scope.launch { tasks.running.collect { r -> _state.update { it.copy(runningTasks = r) } } }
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
            _state.update { it.copy(ai = applied.ai, aiAsk = null) }
        } else {
            _state.update { it.copy(aiAsk = null) }
        }
        note(applied.note)
        return applied.note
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

    /** Sends [text] to ATOM, with the files waiting; the answer, and each step on the phone, appear as lines. */
    fun send(text: String) {
        val message = text.trim()
        val files = _state.value.files
        if ((message.isEmpty() && files.isEmpty()) || _state.value.working) return
        val ai = _state.value.ai
        if (ai == null) {
            note("Choose an AI first (the AI button), so ATOM can answer here.")
            return
        }
        add(Line(Who.You, ChatFiles.shown(message, files)))
        _state.update { it.copy(working = true, files = emptyList()) }
        scope.launch {
            val reply = runCatching { chatFor(ai).send(message, files, context) { step -> add(Line(Who.Step, step)) } }
            reply.onSuccess { add(Line(Who.Atom, it.ifBlank { "(no answer)" })) }
                .onFailure { add(Line(Who.Note, "ATOM could not answer: ${it.message ?: it::class.simpleName}")) }
            _state.update { it.copy(working = false) }
        }
    }

    /** Reads [files] (dropped or picked) to go with the next message; what cannot go is said in the chat. */
    fun attach(files: List<File>) {
        if (files.isEmpty()) return
        scope.launch {
            val loaded = files.map { ChatFiles.load(it) }
            loaded.filterIsInstance<ChatFiles.Outcome.Refused>().forEach { note(it.why) }
            hold(loaded.filterIsInstance<ChatFiles.Outcome.Added>().map { it.file })
        }
    }

    /** A picture pasted from the clipboard, to go with the next message. */
    fun attachPicture(picture: java.awt.image.BufferedImage) {
        scope.launch {
            val n = _state.value.files.count { it.path == null } + 1
            runCatching { ChatFiles.pasted(picture, n) }.onSuccess { hold(listOf(it)) }.onFailure { note("ATOM could not read the pasted picture.") }
        }
    }

    /** Takes [file] off the next message. */
    fun detach(file: ChatFile) = _state.update { s -> s.copy(files = s.files.filter { it !== file }) }

    private fun hold(incoming: List<ChatFile>) {
        var left: String? = null
        _state.update { s -> ChatFiles.add(s.files, incoming).let { (all, note) -> left = note; s.copy(files = all) } }
        left?.let(::note)
    }

    /** The user's answer to the phone's question shown in the window. */
    fun answer(yes: Boolean) {
        val q = _state.value.question ?: return
        _state.update { it.copy(question = null) }
        q.answer.complete(yes)
    }

    private fun chatFor(ai: DesktopAi): Chat =
        chat ?: makeChat(ai, { ownTools() + tasks.tools() + phoneTools() }, _state.value.connected.firstOrNull() ?: "phone").also { chat = it }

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

    /** Starts a new chat: the one open now goes to the past chats, where it can be opened again. */
    fun newChat() {
        if (_state.value.working) return
        keepCurrent()
        ChatLog.clear(home)
        chat = null
        _state.update { it.copy(lines = emptyList(), pastChats = PastChats.all(home)) }
    }

    /** Opens a past chat to carry on with it; the one open now goes to the past chats. */
    fun openChat(id: String) {
        if (_state.value.working) return
        val picked = PastChats.take(home, id) ?: return
        keepCurrent()
        ChatLog.save(home, picked.lines)
        chat = null
        _state.update { s ->
            s.copy(
                lines = picked.lines.mapNotNull { e -> runCatching { Line(Who.valueOf(e.who), e.text) }.getOrNull() },
                pastChats = PastChats.all(home),
            )
        }
    }

    fun deleteChat(id: String) {
        PastChats.delete(home, id)
        _state.update { it.copy(pastChats = PastChats.all(home)) }
    }

    private fun keepCurrent() {
        PastChats.keep(home, _state.value.lines.map { ChatLog.Entry(it.who.name, it.text) })
    }

    /** Puts [text] in the chat box (for a task to make from the Tasks page); the chat takes it once. */
    fun draft(text: String?) = _state.update { it.copy(draft = text) }

    /** The microphone button: starts listening for a spoken message, or stops. The words go to the box, not sent. */
    fun speak() = voice.toggle(_state.value.ai, words = { w -> _state.update { it.copy(spoken = w) } }, note = ::note)

    /** The chat box took the spoken words. */
    fun spokenTaken() = _state.update { it.copy(spoken = null) }

    // ---- tasks ---------------------------------------------------------------------------------------------------

    /** A task's run: the window's AI with this computer's tools and the phone's, in a chat of its own. */
    private suspend fun runTask(task: DesktopTask): String {
        val ai = _state.value.ai ?: throw IllegalStateException("No AI is chosen on this computer. Choose one on the AI page.")
        val c = makeTaskChat(ai, { ownTools() + phoneTools() }, _state.value.connected.firstOrNull() ?: "phone")
        return c.send("This is the scheduled task \"${task.name}\", running now. Do it and answer with the result: ${task.prompt}", context) { }
    }

    /** A reminder's time, or a task that finished: the system's notification and a line in the chat. */
    private fun reminded(title: String, text: String) {
        runCatching { notify(title, text) }
        note(if (title == "Reminder") "Reminder: $text" else "Task \"$title\" ran: ${text.take(300)}")
    }

    // ---- memory --------------------------------------------------------------------------------------------------

    /** Reads what the phone remembers, for the Memory page. */
    fun loadMemory() {
        if (_state.value.memory.loading) return
        _state.update { it.copy(memory = it.memory.copy(loading = true, note = null)) }
        scope.launch {
            val view = withContext(Dispatchers.IO) { runCatching { readMemory() }.getOrElse { MemoryView(problem = MemoryProblem.Failed, note = it.message) } }
            _state.update { it.copy(memory = view) }
        }
    }

    private suspend fun readMemory(): MemoryView {
        if (book.all().isEmpty()) return MemoryView(problem = MemoryProblem.NoPhone)
        val (name, peer) = hub.phone(timeoutMs = 3_000) ?: return MemoryView(problem = MemoryProblem.Away)
        val offered = peer.remoteTools("")
        val read = offered.firstOrNull { it.spec.name == PhoneMemory.READ } ?: return MemoryView(from = name, problem = MemoryProblem.NotShared)
        val items = mutableListOf<PhoneMemory.Item>()
        var offset: Int? = 1
        var section: String? = null
        var pages = 0
        while (offset != null && pages < MEMORY_PAGES) {
            val args = kotlinx.serialization.json.buildJsonObject {
                put("offset", kotlinx.serialization.json.JsonPrimitive(offset))
                put("limit", kotlinx.serialization.json.JsonPrimitive(400))
            }
            val r = read.run(args, context)
            if (r.isError) return MemoryView(from = name, problem = MemoryProblem.Failed, note = r.text)
            val page = PhoneMemory.parse(r.text, section)
            items += page.items
            offset = page.nextOffset
            section = page.section
            pages++
        }
        return MemoryView(
            items = items.distinctBy { (it.line == null) to it.text.lowercase() },
            from = name,
            canForget = offered.any { it.spec.name == PhoneMemory.FORGET },
        )
    }

    /** Takes [item] out of the phone's memory; the user said yes in the window already. */
    fun forgetMemory(item: PhoneMemory.Item) {
        val line = item.line ?: return
        scope.launch {
            val said = withContext(Dispatchers.IO) {
                runCatching {
                    val peer = hub.phone(timeoutMs = 3_000)?.second ?: return@runCatching "Your phone is not connected, so nothing was forgotten."
                    val forget = peer.remoteTools("").firstOrNull { it.spec.name == PhoneMemory.FORGET }
                        ?: return@runCatching "Your phone cannot forget from here. Update ATOM on the phone, or forget it there."
                    val r = forget.run(kotlinx.serialization.json.buildJsonObject { put("text", kotlinx.serialization.json.JsonPrimitive(line)) }, yes)
                    if (r.isError) "Not forgotten: ${r.text}" else null
                }.getOrElse { "Not forgotten: ${it.message}" }
            }
            _state.update { s ->
                val m = s.memory
                s.copy(memory = if (said == null) m.copy(items = m.items?.filter { it != item }, note = "Forgotten: ${item.text}") else m.copy(note = said))
            }
        }
    }

    /** For what the user already said yes to in the window (forgetting an item): the phone's own question is yes. */
    private val yes = object : ToolContext {
        override val taskId = "desktop-memory"
        override suspend fun confirm(action: String) = true
    }

    // ---- the phone's AI ------------------------------------------------------------------------------------------

    /** "Use the same AI as my phone": the phone asks its user to send its AI setup here; it then arrives by itself. */
    fun askPhoneAi() {
        if (_state.value.aiAsk == ASKING) return
        _state.update { it.copy(aiAsk = ASKING) }
        scope.launch {
            val said = withContext(Dispatchers.IO) {
                runCatching {
                    val peer = hub.phone(timeoutMs = 3_000)?.second ?: return@runCatching "Your phone is not connected. Open ATOM on the phone and try again."
                    if (peer.askSetup()) "Now tap Copy on your phone, in ATOM's message. It is set up here by itself."
                    else "On your phone, open Settings › Linked devices and tap Copy my AI setup."
                }.getOrElse { "Your phone did not answer: ${it.message}" }
            }
            _state.update { if (it.aiAsk == ASKING) it.copy(aiAsk = said) else it }
        }
    }

    // ---- offline AI ----------------------------------------------------------------------------------------------

    @Volatile
    private var stopDownload = false

    /** Looks for Ollama and the models it has. */
    fun checkOffline() {
        scope.launch {
            val have = withContext(Dispatchers.IO) { localAi.installed() }
            _state.update { it.copy(local = it.local.copy(checked = true, ollama = have != null, installed = have.orEmpty())) }
        }
    }

    /** Uses [model] for chat: at once when Ollama has it, else after downloading it with progress (stoppable). */
    fun useOfflineModel(model: String) {
        if (_state.value.local.downloading != null) return
        stopDownload = false
        _state.update { it.copy(local = it.local.copy(downloading = model, done = 0, total = 0, note = null), offline = "Getting $model ready…") }
        scope.launch {
            val problem = withContext(Dispatchers.IO) {
                val have = localAi.installed() ?: return@withContext "Ollama is not running. Open it, or get it from ${LocalAi.DOWNLOAD_PAGE}."
                if (have.none { it.name == model }) {
                    var shown = -1
                    localAi.download(model, { stopDownload }) { done, total ->
                        val pct = (done * 100 / total).toInt()
                        _state.update { it.copy(local = it.local.copy(done = done, total = total)) }
                        if (pct != shown) {
                            shown = pct
                            _state.update { it.copy(offline = "Downloading $model: $pct%") }
                        }
                    }?.let { return@withContext it }
                }
                null
            }
            val installed = withContext(Dispatchers.IO) { localAi.installed() }
            if (problem == null) {
                val ai = localAi.ai(model)
                DesktopAi.save(home, ai)
                chat = null
                _state.update { it.copy(ai = ai) }
                note("Offline AI ready: $model. Chats now stay on this computer.")
            }
            _state.update {
                it.copy(
                    offline = null,
                    local = it.local.copy(
                        downloading = null, note = problem, checked = true, ollama = installed != null,
                        installed = installed ?: it.local.installed,
                    ),
                )
            }
        }
    }

    /** Stops the download going on. */
    fun stopOfflineDownload() {
        stopDownload = true
    }

    // Last, once everything the runs use is in place: tasks due now may start at once.
    init {
        tasks.start()
    }

    companion object {
        private const val MEMORY_PAGES = 10
        private const val ASKING = "Asking your phone…"
        const val PAIRING_MS = 5 * 60_000L
        const val QUESTION_MS = 5 * 60_000L
        private const val SETUP_SEEN = "setup-seen"
    }
}
