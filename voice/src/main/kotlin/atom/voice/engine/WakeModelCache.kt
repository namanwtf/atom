package atom.voice.engine

import atom.core.ondevice.WakeModels
import atom.core.ondevice.WakeModelsLoad

/**
 * The "Hey ATOM" models for one service lifetime: loaded by the first listening session, reused by every later one
 * (after a pause for screen off or battery, after a command, after the microphone was busy), closed with the
 * service. Loading reads about 2.4 MB from the pack and prepares three interpreters, so doing it once saves that
 * work on every resume. Nothing runs while the models are only held: no thread, no timer, no wake lock.
 *
 * One session uses the models at a time: [acquire] waits until the previous session has called [release] (a
 * stopped session may still be finishing its last frame). A failed load is not kept, so the next session tries
 * again (for example once the on-device AI pack is installed). Thread-safe.
 */
internal class WakeModelCache(
    private val load: () -> WakeModelsLoad,
    /** Called on the loading thread after each successful load. */
    private val onLoaded: () -> Unit = {},
) {
    companion object {
        const val REASON_CLOSED = "Stopped"
    }

    private val lock = Object()
    private var models: WakeModels? = null
    private var inUse = false
    private var closed = false

    /** Successful loads so far (one per service lifetime unless a load failed in between). */
    @Volatile
    var loads: Int = 0
        private set

    /** The models for one session; pair every [WakeModelsLoad.Ok] with [release]. Blocks while another session has them. */
    fun acquire(): WakeModelsLoad {
        synchronized(lock) {
            while (inUse && !closed) lock.wait()
            if (closed) return WakeModelsLoad.Failed(REASON_CLOSED)
            inUse = true
            models?.let { return WakeModelsLoad.Ok(it) }
        }
        val result = runCatching(load).getOrElse { WakeModelsLoad.Failed(it.message ?: it.javaClass.simpleName) }
        synchronized(lock) {
            if (result is WakeModelsLoad.Ok && !closed) {
                models = result.models
                loads++
            } else {
                if (result is WakeModelsLoad.Ok) runCatching { result.models.close() }
                inUse = false
                lock.notifyAll()
                return if (result is WakeModelsLoad.Ok) WakeModelsLoad.Failed(REASON_CLOSED) else result
            }
        }
        onLoaded()
        return result
    }

    /**
     * The session is done with the models; they stay loaded for the next one unless the cache was closed or
     * [discard] is set (the session ended with an error, so the next one loads them afresh).
     */
    fun release(discard: Boolean = false) {
        synchronized(lock) {
            inUse = false
            if (closed || discard) closeModels()
            lock.notifyAll()
        }
    }

    /** Frees the models now, or when the session using them releases them. Later [acquire] calls fail. */
    fun close() {
        synchronized(lock) {
            closed = true
            if (!inUse) closeModels()
            lock.notifyAll()
        }
    }

    private fun closeModels() {
        models?.let { runCatching { it.close() } }
        models = null
    }
}
