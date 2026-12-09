package atom.app.today

import android.content.Context
import atom.app.data.ModelRole
import atom.app.engine.RoutedEngine
import atom.app.graph
import atom.context.sources.Otp
import atom.core.llm.LlmEvent
import atom.core.llm.ReasoningEffort
import atom.core.llm.ReasoningSupport
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Writes and keeps the day's story ([DayStory]) with the model the user picked for titles (the light model, else the
 * main one). Only while the user has it on; only while ATOM is open (the Today screen or the empty chat asks), never
 * in the background; at most every [DayStory.MIN_GAP_MS], and only when a notification came in since the last one.
 */
object DayStories {
    private const val TIMEOUT_MS = 60_000L
    private val lock = Mutex()
    private val _writing = MutableStateFlow(false)

    /** The model's last reply, in memory only (never saved or logged); read by the debug test hook. */
    @Volatile
    var lastReply: String? = null
        private set

    /** True while a story is being written. */
    val writing: StateFlow<Boolean> = _writing.asStateFlow()

    /** The kept story, or empty (off, never written, or nothing needed the user). */
    fun cached(context: Context): List<StoryLine> {
        val prefs = TodayPrefs(context)
        return if (prefs.storyOn) prefs.story else emptyList()
    }

    /**
     * Writes a new story from [inputs] when one is due (or [force]), keeps it and returns it; null when nothing was
     * written (off, not due, no model, or the call failed: the kept story stays).
     */
    suspend fun refresh(context: Context, inputs: TodayInputs, force: Boolean = false): List<StoryLine>? {
        val app = context.applicationContext
        val prefs = TodayPrefs(app)
        if (!prefs.storyOn || inputs.notices == null) return null
        val newest = inputs.notices.maxOfOrNull { it.postedAt } ?: return null
        if (!DayStory.due(inputs.now, prefs.storyAt, prefs.storyBasis, newest, force)) return null
        if (!lock.tryLock()) return null
        _writing.value = true
        try {
            val raw = withContext(Dispatchers.IO) { write(app, DayStory.input(inputs, Otp::extract)) } ?: return null
            lastReply = raw
            val lines = DayStory.parse(raw, inputs.notices) ?: return null
            prefs.story = lines
            prefs.storyAt = inputs.now
            prefs.storyBasis = newest
            return lines
        } finally {
            _writing.value = false
            lock.unlock()
        }
    }

    /** One call to the light model; null when there is no model or it did not answer in time. */
    private suspend fun write(app: Context, input: String): String? {
        val graph = app.graph
        val selection = runCatching { graph.modelRoles.resolve(ModelRole.Title, null) }.getOrNull() ?: return null
        val chosen = runCatching { graph.modelRoles.resolveReasoning(ModelRole.Title, selection, null) }.getOrNull()
        var routed: RoutedEngine? = null
        try {
            val engine = runCatching { graph.router.acquire(selection, hostedSearch = false) }.getOrNull()?.also { routed = it } ?: return null
            val reasoning = if (chosen == null && ReasoningSupport.of(engine.reasoning.supported, engine.reasoning.levels).canDisable) ReasoningEffort.Off else chosen
            val thinks = reasoning != ReasoningEffort.Off && engine.reasoning.supported
            return withTimeoutOrNull(TIMEOUT_MS) {
                runCatching {
                    val text = StringBuilder()
                    engine.engine.stream(DayStory.request(engine.model, input, reasoning, thinks)).collect { if (it is LlmEvent.TextDelta) text.append(it.text) }
                    text.toString()
                }.getOrNull()
            }?.takeIf { it.isNotBlank() }
        } finally {
            routed?.let { graph.router.release(it) }
        }
    }

    /** Turns the story off and forgets the kept one. */
    fun turnOff(context: Context) {
        val prefs = TodayPrefs(context)
        prefs.storyOn = false
        prefs.story = emptyList()
        prefs.storyAt = 0L
        prefs.storyBasis = 0L
    }
}
