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
 * page, or weekly on Wi-Fi) over the copy bundled with the app. Loaded once, off the main thread.
 */
object ModelPrices {
    /** Same file the Models page writes its online copy to. */
    const val CACHE_FILE = "atom4_models_dev_catalog.json"

    private val mutex = Mutex()

    @Volatile
    private var index: Map<String, ModelPrice>? = null

    /** The phone's copy holds prices. Copies saved by older versions have none and are refreshed at once. */
    @Volatile
    private var cachePriced = false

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
        cachePriced = true
        index = (index.orEmpty()) + fresh
    }

    /**
     * Loads the prices, then refreshes the phone's copy of the catalog when it is missing or older than a week and
     * the phone is on Wi-Fi (the same public download the Models page makes), so the meter knows new models.
     */
    suspend fun preload(context: Context) {
        if (index == null) load(context)
        val file = File(context.cacheDir, CACHE_FILE)
        val age = System.currentTimeMillis() - file.lastModified()
        if (file.exists() && cachePriced && age in 0 until REFRESH_AFTER_MS) return
        if (!unmetered(context)) return
        val fresh = runCatching { withContext(Dispatchers.IO) { ModelsDev.fetch() } }.getOrNull() ?: return
        if (fresh.isEmpty()) return
        withContext(Dispatchers.IO) { runCatching { file.writeText(ModelsDev.encodeCache(fresh)) } }
        update(fresh)
    }

    private const val REFRESH_AFTER_MS = 7L * 24 * 60 * 60 * 1000

    private fun unmetered(context: Context): Boolean = runCatching {
        val cm = context.getSystemService(android.net.ConnectivityManager::class.java) ?: return false
        val caps = cm.getNetworkCapabilities(cm.activeNetwork) ?: return false
        caps.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_NOT_METERED) &&
            caps.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_VALIDATED)
    }.getOrDefault(false)

    private suspend fun load(context: Context): Map<String, ModelPrice> = mutex.withLock {
        index?.let { return@withLock it }
        val built = withContext(Dispatchers.IO) {
            val bundled = runCatching { ModelsDev.bundled()?.providers }.getOrNull().orEmpty()
            val cached = runCatching {
                val f = File(context.cacheDir, CACHE_FILE)
                if (f.exists()) ModelsDev.decodeCache(f.readText()) else null
            }.getOrNull().orEmpty()
            val cachedPrices = ModelsDev.priceIndex(cached)
            cachePriced = cachedPrices.isNotEmpty()
            ModelsDev.priceIndex(bundled) + cachedPrices
        }
        index = built
        built
    }
}
