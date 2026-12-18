package atom.app.agent

import android.content.Context
import atom.core.llm.ModelPrice
import atom.llm.cloud.CatalogProvider
import atom.llm.cloud.ModelsDev
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File

/**
 * List prices for the cost meter: the community catalog's latest copy on this phone (refreshed on the Models
 * page) over the copy bundled with the app. Loaded once, off the main thread.
 */
object ModelPrices {
    /** Same file the Models page writes its online copy to. */
    const val CACHE_FILE = "atom4_models_dev_catalog.json"

    private val mutex = Mutex()

    @Volatile
    private var index: Map<String, ModelPrice>? = null

    /** The price of [modelId], or null when the catalog has none (on-device, custom or unlisted models). */
    suspend fun of(context: Context, modelId: String?): ModelPrice? {
        if (modelId.isNullOrBlank()) return null
        val idx = index ?: load(context)
        return ModelsDev.priceFor(idx, modelId)
    }

    /** Estimated cost of one request in millionths of a dollar, or null without a price. */
    suspend fun costMicros(context: Context, call: atom.core.agent.ModelCallStats): Long? =
        of(context, call.model)?.costMicros(call.inputTokens, call.outputTokens, call.cacheReadTokens)

    /** A fresher catalog arrived (the Models page fetched it online): its prices win from now on. */
    fun update(providers: List<CatalogProvider>) {
        val fresh = ModelsDev.priceIndex(providers)
        if (fresh.isEmpty()) return
        index = (index.orEmpty()) + fresh
    }

    suspend fun preload(context: Context) {
        if (index == null) load(context)
    }

    private suspend fun load(context: Context): Map<String, ModelPrice> = mutex.withLock {
        index?.let { return@withLock it }
        val built = withContext(Dispatchers.IO) {
            val bundled = runCatching { ModelsDev.bundled()?.providers }.getOrNull().orEmpty()
            val cached = runCatching {
                val f = File(context.cacheDir, CACHE_FILE)
                if (f.exists()) ModelsDev.decodeCache(f.readText()) else null
            }.getOrNull().orEmpty()
            ModelsDev.priceIndex(bundled) + ModelsDev.priceIndex(cached)
        }
        index = built
        built
    }
}
