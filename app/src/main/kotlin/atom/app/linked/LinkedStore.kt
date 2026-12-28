package atom.app.linked

import android.content.Context
import android.util.Log
import atom.core.io.AtRest
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.json.Json
import java.io.File

/** Settings > Linked devices, sealed at rest in ATOM's own files. */
internal object LinkedStore {
    private const val TAG = "LinkedStore"
    private const val FILE = "linked_devices.json"
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val lock = Any()
    private val flow = MutableStateFlow<LinkedState?>(null)

    /** The state, read once from disk and then kept current by [update]. */
    fun state(context: Context): StateFlow<LinkedState?> {
        if (flow.value == null) synchronized(lock) { if (flow.value == null) flow.value = read(context) }
        return flow.asStateFlow()
    }

    fun get(context: Context): LinkedState = state(context).value ?: LinkedState()

    fun update(context: Context, change: (LinkedState) -> LinkedState): LinkedState = synchronized(lock) {
        val after = change(flow.value ?: read(context))
        runCatching { AtRest.writeTextAtomic(file(context), json.encodeToString(LinkedState.serializer(), after)) }
            .onFailure { Log.w(TAG, "could not keep linked devices: ${it.javaClass.simpleName}") }
        flow.value = after
        after
    }

    private fun file(context: Context) = File(context.applicationContext.filesDir, FILE)

    private fun read(context: Context): LinkedState {
        val text = try {
            AtRest.readTextOrNull(file(context)) ?: return LinkedState()
        } catch (e: AtRest.KeyUnavailable) {
            return LinkedState()
        } catch (e: AtRest.Unreadable) {
            AtRest.setAside(file(context))
            return LinkedState()
        } catch (e: Exception) {
            return LinkedState()
        }
        return runCatching { json.decodeFromString(LinkedState.serializer(), text) }.getOrDefault(LinkedState())
    }
}
