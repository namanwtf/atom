package atom.voice

import android.content.Context
import atom.core.io.AtRest
import atom.voice.engine.VoicePrint
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * The voice the user taught "Hey ATOM" (Settings > Speech > Teach ATOM your voice): a few of the wake-word model's
 * feature windows, not a recording. Kept sealed with ATOM's at-rest key on this phone only, never sent anywhere,
 * and gone with "Forget my voice".
 */
object YourVoice {
    /** What is taught now: how many takes, and when (epoch ms). */
    data class Taught(val takes: Int, val at: Long)

    private const val FILE = "wake/your_voice.bin"
    private const val CENTER_ASSET = "wake/center.f32"
    private const val MAGIC = 0x41565031 // "AVP1"

    private val mutable = MutableStateFlow<Taught?>(null)

    /** Null until [refresh] ran once, or when nothing is taught. */
    val taught: StateFlow<Taught?> = mutable.asStateFlow()

    private val lock = Any()
    private var loaded = false
    private var print: VoicePrint? = null
    private var center: FloatArray? = null

    /** Reads what is taught (cheap after the first call). */
    fun refresh(context: Context) {
        synchronized(lock) { ensureLoaded(context.applicationContext) }
    }

    /** The taught voice for a listening session, or null. Any thread. */
    internal fun print(context: Context): VoicePrint? = synchronized(lock) {
        ensureLoaded(context.applicationContext)
        print
    }

    /** The average speaker's window the comparisons are made against (assets/wake/center.f32, 16 x 96 floats). */
    internal fun center(context: Context): FloatArray = synchronized(lock) {
        center ?: readCenter(context.applicationContext).also { center = it }
    }

    /**
     * Saves [windows] (each 16 x 96) from [takes] takes, replacing what was taught. Throws [AtRest.Unreadable] when the
     * at-rest key is not available (nothing is then saved).
     */
    internal fun save(context: Context, windows: List<FloatArray>, takes: Int) {
        val app = context.applicationContext
        val at = System.currentTimeMillis()
        val buf = ByteBuffer.allocate(4 + 4 + 8 + 4 + windows.size * VoicePrint.WINDOW_VALUES * 4).order(ByteOrder.LITTLE_ENDIAN)
        buf.putInt(MAGIC).putInt(takes).putLong(at).putInt(windows.size)
        for (w in windows) for (v in w) buf.putFloat(v)
        val sealed = AtRest.seal(buf.array())
        synchronized(lock) {
            val file = File(app.filesDir, FILE)
            file.parentFile?.mkdirs()
            val tmp = File(file.parentFile, file.name + ".tmp")
            tmp.writeBytes(sealed)
            if (!tmp.renameTo(file)) {
                tmp.delete()
                throw java.io.IOException("Could not save your voice")
            }
            print = VoicePrint(center(app), windows)
            loaded = true
            mutable.value = Taught(takes, at)
        }
        Wake.onVoiceChanged()
    }

    /** Forgets the taught voice. */
    fun forget(context: Context) {
        synchronized(lock) {
            File(context.applicationContext.filesDir, FILE).delete()
            print = null
            loaded = true
            mutable.value = null
        }
        Wake.onVoiceChanged()
    }

    private fun ensureLoaded(app: Context) {
        if (loaded) return
        val file = File(app.filesDir, FILE)
        val read = if (file.isFile) runCatching { parse(AtRest.open(file.readBytes()), app) }.getOrNull() else null
        // An unreadable file (no key yet, or damaged) is tried again on the next call; a missing one is final.
        loaded = read != null || !file.isFile
        print = read?.second
        mutable.value = read?.first
    }

    private fun parse(bytes: ByteArray, app: Context): Pair<Taught, VoicePrint>? {
        val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        if (bytes.size < 20 || buf.int != MAGIC) return null
        val takes = buf.int
        val at = buf.long
        val count = buf.int
        if (count <= 0 || buf.remaining() != count * VoicePrint.WINDOW_VALUES * 4) return null
        val windows = List(count) { FloatArray(VoicePrint.WINDOW_VALUES) { buf.float } }
        return Taught(takes, at) to VoicePrint(center(app), windows)
    }

    private fun readCenter(app: Context): FloatArray {
        val bytes = app.assets.open(CENTER_ASSET).use { it.readBytes() }
        require(bytes.size == VoicePrint.WINDOW_VALUES * 4) { "bad $CENTER_ASSET" }
        val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        return FloatArray(VoicePrint.WINDOW_VALUES) { buf.float }
    }
}
