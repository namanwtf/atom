package atom.app.ondevice

import android.content.Context
import android.graphics.Bitmap
import android.util.Log
import atom.core.ocr.TextLine
import atom.core.ocr.TextReader
import atom.core.ondevice.TextModels
import atom.core.ondevice.TextModelsLoad
import atom.device.screen.ScreenText
import atom.models.TextReadingFiles
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json

/**
 * "Read text in pictures": the screen's picture is read on the phone (see [ScreenText]) when the outline misses
 * its text. Needs the on-device AI pack (it runs the models) and the text-reading files (about 34 MB, downloaded when
 * switched on). Nothing leaves the phone. Off by default.
 */
object TextReading {
    sealed interface State {
        data object Off : State
        data class Downloading(val done: Long, val total: Long) : State
        /** On, files ready, waiting for the on-device AI pack. */
        data object NeedsPack : State
        data object Ready : State
        data class Failed(val reason: String) : State
    }

    private const val TAG = "TextReading"
    private const val PREFS = "text_reading"
    private const val KEY_ON = "on"

    /** The models are closed after this long unused, to give their memory back. */
    private const val IDLE_MS = 90_000L

    /** One read of a screen stops after this long, with what it has. */
    private const val READ_BUDGET_MS = 10_000L

    private val _state = MutableStateFlow<State>(State.Off)
    val state: StateFlow<State> = _state.asStateFlow()

    private lateinit var app: Context
    private lateinit var scope: CoroutineScope
    private var download: Job? = null

    val sizeBytes: Long get() = TextReadingFiles.TOTAL_BYTES

    private fun dir() = File(app.filesDir, TextReadingFiles.DIR)

    private fun prefs() = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun init(context: Context, appScope: CoroutineScope) {
        app = context.applicationContext
        scope = appScope
        scope.launch(Dispatchers.IO) {
            if (prefs().getBoolean(KEY_ON, false)) refresh()
            // The pack arriving (or leaving) changes whether reading can run.
            OnDevicePack.ready.collectLatest { if (prefs().getBoolean(KEY_ON, false)) refresh() }
        }
    }

    /** Switching on and off run one at a time, so a quick off-then-on never deletes files a new download wrote. */
    private val switching = Mutex()

    /** Switches reading on: downloads what is missing, then provides the reader. */
    fun enable() {
        prefs().edit().putBoolean(KEY_ON, true).apply()
        scope.launch(Dispatchers.IO) {
            switching.withLock {
                if (!prefs().getBoolean(KEY_ON, false) || download?.isActive == true) return@withLock
                download = scope.launch(Dispatchers.IO) {
                    if (!TextReadingFiles.installed(dir())) {
                        _state.value = State.Downloading(0, sizeBytes)
                        try {
                            TextReadingFiles.download(dir()) { done, total -> _state.value = State.Downloading(done, total) }
                        } catch (e: Exception) {
                            if (e is kotlinx.coroutines.CancellationException) throw e
                            Log.w(TAG, "download failed", e)
                            _state.value = State.Failed(e.message ?: "The download failed; try again.")
                            return@launch
                        }
                    }
                    refresh()
                }
            }
        }
    }

    /** Switches reading off and deletes the files. */
    fun disable() {
        prefs().edit().putBoolean(KEY_ON, false).apply()
        ScreenText.reader = null
        scope.launch(Dispatchers.IO) {
            switching.withLock {
                // Switched back on meanwhile: the files stay.
                if (prefs().getBoolean(KEY_ON, false)) return@withLock
                // The download stops before its files are deleted.
                download?.cancelAndJoin()
                download = null
                reader.close()
                TextReadingFiles.delete(dir())
                _state.value = State.Off
            }
        }
    }

    private fun refresh() {
        if (!prefs().getBoolean(KEY_ON, false)) return
        if (!TextReadingFiles.installed(dir())) {
            ScreenText.reader = null
            if (_state.value !is State.Downloading) _state.value = State.Failed("The text-reading files are missing; switch it off and on again.")
            return
        }
        if (!OnDevicePack.ready.value) {
            ScreenText.reader = null
            _state.value = State.NeedsPack
            return
        }
        ScreenText.reader = reader
        _state.value = State.Ready
    }

    /** For the phone tests: reads [bitmap] now, loading the models if needed. Null when not ready. */
    suspend fun readNow(bitmap: Bitmap, budgetMs: Long = READ_BUDGET_MS): List<TextLine>? = reader.read(bitmap, budgetMs)

    /** What the last read did (stage times, boxes found, raw texts), for the phone tests. */
    fun lastStats(): String = reader.stats()

    private val reader = PackReader()

    /** Loads the models through the pack on first use and closes them after [IDLE_MS] unused. */
    private class PackReader : ScreenText.Reader {
        private val mutex = Mutex()
        private var models: TextModels? = null
        private var textReader: TextReader? = null
        private var idle: Job? = null

        override suspend fun read(bitmap: Bitmap): List<TextLine>? = read(bitmap, READ_BUDGET_MS)

        /** How long preparing the models took when they last loaded (ms), for the phone tests and the log. */
        @Volatile
        var warmUpMs = 0L

        fun stats(): String = textReader?.lastStats?.let { "${models?.info} warm-up=${warmUpMs}ms ${it.withTexts()}" } ?: "not loaded"

        override fun lastReadStoppedEarly(): Boolean = textReader?.lastStats?.stoppedEarly == true

        suspend fun read(bitmap: Bitmap, budgetMs: Long): List<TextLine>? = withContext(Dispatchers.Default) {
            mutex.withLock {
                idle?.cancel()
                val r = textReader ?: open() ?: return@withLock null
                val w = bitmap.width
                val h = bitmap.height
                val pixels = IntArray(w * h)
                bitmap.getPixels(pixels, 0, w, 0, 0, w, h)
                val started = System.nanoTime()
                val lines = r.read(pixels, w, h, deadlineNanos = started + budgetMs * 1_000_000)
                Log.i(TAG, "read ${lines.size} lines from ${w}x$h in ${(System.nanoTime() - started) / 1_000_000} ms: ${r.lastStats}")
                idle = scope.launch {
                    delay(IDLE_MS)
                    close()
                }
                lines
            }
        }

        private fun open(): TextReader? {
            val dir = File(app.filesDir, TextReadingFiles.DIR)
            if (!TextReadingFiles.installed(dir)) return null
            val engines = runCatching { OnDevicePack.engines() }.getOrNull() ?: return null
            val load = engines.textModels(
                File(dir, TextReadingFiles.DETECTOR.name).path,
                File(dir, TextReadingFiles.RECOGNIZER.name).path,
            )
            val m = when (load) {
                is TextModelsLoad.Ok -> load.models
                is TextModelsLoad.Failed -> {
                    Log.w(TAG, load.reason)
                    _state.value = State.Failed(load.reason)
                    return null
                }
            }
            val vocabulary = runCatching {
                Json.decodeFromString<List<String>>(File(dir, TextReadingFiles.VOCABULARY.name).readText())
            }.getOrNull()
            val built = try {
                TextReader(m, vocabulary ?: emptyList())
            } catch (e: IllegalArgumentException) {
                m.close()
                _state.value = State.Failed(e.message ?: "The text-reading vocabulary is damaged.")
                return null
            }
            // The models are kept only once they have run: a model that fails on its first run is closed, not reused.
            return try {
                warmUpMs = built.warmUp()
                models = m
                textReader = built
                Log.i(TAG, "models loaded and prepared in $warmUpMs ms (${m.info})")
                built
            } catch (e: Exception) {
                Log.w(TAG, "the text models failed their first run", e)
                runCatching { m.close() }
                _state.value = State.Failed("The text-reading models could not run on this phone.")
                null
            }
        }

        suspend fun close() = mutex.withLock {
            textReader = null
            models?.let { runCatching { it.close() } }
            models = null
        }
    }
}
