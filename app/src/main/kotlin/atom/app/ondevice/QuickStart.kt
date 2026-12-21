package atom.app.ondevice

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.StatFs
import atom.app.AppGraph
import atom.app.data.EngineSelection
import atom.models.CatalogModel
import atom.models.DownloadState
import atom.models.ModelCatalog
import atom.models.ModelFormat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.takeWhile
import kotlinx.coroutines.launch

/** Where "On this phone" stands, for the start card on the empty home. */
sealed interface QuickStartState {
    data object Idle : QuickStartState

    /** Working: [percent] of everything still to fetch (pack and model together); [waitingForWifi] while queued. */
    data class Working(val percent: Int, val waitingForWifi: Boolean = false) : QuickStartState

    /** On mobile data with more than [QuickStartPlan.MOBILE_ASK_BYTES] to fetch: asks before using it. */
    data class AskMobileData(val bytes: Long) : QuickStartState
    data class Failed(val reason: QuickStartPlan.Problem) : QuickStartState
    data object Done : QuickStartState
}

/**
 * The decisions behind one-tap "On this phone", kept pure so they are unit-tested: which model suits this phone,
 * whether the network and storage allow the download, and one progress number over pack and model together.
 */
object QuickStartPlan {
    /** More than this on mobile data asks first. */
    const val MOBILE_ASK_BYTES = 200L * 1024 * 1024

    /** Space kept free beyond the download itself, so the phone is not filled to the last byte. */
    const val STORAGE_MARGIN_BYTES = 500L * 1024 * 1024

    /** Used for the pack until its real size is known (the 4.0.33 pack is 32 MB). */
    const val PACK_ESTIMATE_BYTES = 40L * 1024 * 1024

    /** The everyday pick when the phone has room for it, else the tiny one. Ids from [ModelCatalog]. */
    const val EVERYDAY = "gemma-4-e2b-it-litertlm"
    const val TINY = "qwen3-0.6b-litertlm"
    const val EVERYDAY_MIN_RAM_GB = 6

    enum class Net { None, Unmetered, Metered }

    enum class Problem { NoNetwork, LowStorage, PackFailed, ModelFailed }

    sealed interface NetDecision {
        /** Go ahead; [wifiOnly] keeps the model download waiting for Wi-Fi. */
        data class Go(val wifiOnly: Boolean) : NetDecision
        data class AskMobile(val bytes: Long) : NetDecision
        data object NoNetwork : NetDecision
    }

    /**
     * The model for a first start: the everyday pick (strong chat and tool calls, sees photos) from 6 GB of RAM, the
     * tiny one below. If either is missing from [catalog], the smallest ungated, checksummed model that fits.
     */
    fun pickModel(ramGb: Int, catalog: List<CatalogModel> = ModelCatalog.curated): CatalogModel {
        val wanted = if (ramGb >= EVERYDAY_MIN_RAM_GB) EVERYDAY else TINY
        catalog.firstOrNull { it.id == wanted }?.let { return it }
        val usable = catalog.filter { !it.gated && it.sha256 != null }
        return usable.filter { it.minRamGb <= ramGb }.sortedWith(compareBy({ it.format != ModelFormat.LiteRtLm }, { it.sizeBytes })).firstOrNull()
            ?: usable.minByOrNull { it.sizeBytes }
            ?: catalog.minBy { it.sizeBytes }
    }

    /** Bytes still to fetch: the pack unless it is in, the model unless it is installed. */
    fun bytesNeeded(packReady: Boolean, packBytes: Long?, modelInstalled: Boolean, model: CatalogModel): Long =
        (if (packReady) 0L else packBytes?.takeIf { it > 0 } ?: PACK_ESTIMATE_BYTES) + (if (modelInstalled) 0L else model.sizeBytes)

    /**
     * Wi-Fi: go. Mobile data: go for small downloads or once the user said yes ([mobileAllowed] true); ask for big ones
     * unless the user chose to wait for Wi-Fi ([mobileAllowed] false), which goes ahead queued for Wi-Fi.
     */
    fun network(net: Net, bytes: Long, mobileAllowed: Boolean?): NetDecision = when {
        bytes <= 0L -> NetDecision.Go(wifiOnly = false)
        net == Net.Unmetered -> NetDecision.Go(wifiOnly = true)
        mobileAllowed == false -> NetDecision.Go(wifiOnly = true)
        net == Net.None -> NetDecision.NoNetwork
        bytes <= MOBILE_ASK_BYTES || mobileAllowed == true -> NetDecision.Go(wifiOnly = false)
        else -> NetDecision.AskMobile(bytes)
    }

    fun enoughStorage(freeBytes: Long, bytes: Long): Boolean = freeBytes >= bytes + STORAGE_MARGIN_BYTES

    /** One number for the card: bytes done over bytes to fetch, pack and model together. */
    fun percent(packDone: Long, packTotal: Long, modelDone: Long, modelTotal: Long): Int {
        val total = packTotal.coerceAtLeast(0) + modelTotal.coerceAtLeast(0)
        if (total <= 0L) return 0
        val done = packDone.coerceIn(0, packTotal.coerceAtLeast(0)) + modelDone.coerceIn(0, modelTotal.coerceAtLeast(0))
        return ((done * 100) / total).toInt().coerceIn(0, 99)
    }
}

/**
 * One tap on "On this phone": gets the on-device pack (loaded inside ATOM, so no install screen), downloads the
 * model that suits this phone, chooses it, and reports one progress number to the start card. Runs on the app's
 * scope, so leaving the chat does not stop it; a second tap while it runs does nothing.
 */
object QuickStart {
    private val _state = MutableStateFlow<QuickStartState>(QuickStartState.Idle)
    val state: StateFlow<QuickStartState> = _state.asStateFlow()

    @Volatile private var job: Job? = null

    /** [mobileData]: null asks before a big download on mobile data, true uses it, false waits for Wi-Fi. */
    fun start(context: Context, graph: AppGraph, mobileData: Boolean? = null) {
        if (job?.isActive == true) return
        val app = context.applicationContext
        job = graph.appScope.launch(Dispatchers.IO) { run(app, graph, mobileData) }
    }

    private suspend fun run(app: Context, graph: AppGraph, mobileData: Boolean?) {
        _state.value = QuickStartState.Working(0)
        val model = QuickStartPlan.pickModel(ramGb(app))
        val store = graph.models
        val modelInstalled = store.installed.value.any { it.id == model.id }
        val packReady = OnDevicePack.state.value is PackState.Ready
        if (!packReady) OnDevicePack.refreshOffer()
        val packBytes = (OnDevicePack.offer.value as? PackOffer.Available)?.bytes
        val bytes = QuickStartPlan.bytesNeeded(packReady, packBytes, modelInstalled, model)

        val decision = QuickStartPlan.network(net(app), bytes, mobileData)
        when (decision) {
            QuickStartPlan.NetDecision.NoNetwork -> return fail(QuickStartPlan.Problem.NoNetwork)
            is QuickStartPlan.NetDecision.AskMobile -> {
                _state.value = QuickStartState.AskMobileData(decision.bytes)
                return
            }
            is QuickStartPlan.NetDecision.Go -> Unit
        }
        if (!QuickStartPlan.enoughStorage(freeBytes(app), bytes)) return fail(QuickStartPlan.Problem.LowStorage)
        val wifiOnly = (decision as QuickStartPlan.NetDecision.Go).wifiOnly
        val packTotal = if (packReady) 0L else packBytes ?: QuickStartPlan.PACK_ESTIMATE_BYTES
        val modelTotal = if (modelInstalled) 0L else model.sizeBytes

        if (!packReady) {
            val watch = graph.appScope.launch {
                OnDevicePack.state.takeWhile { it !is PackState.Ready && it !is PackState.Failed }.collect { s ->
                    if (s is PackState.Downloading) {
                        _state.value = QuickStartState.Working(QuickStartPlan.percent(s.done, s.total.takeIf { it > 0 } ?: packTotal, 0, modelTotal))
                    }
                }
            }
            if (wifiOnly && net(app) != QuickStartPlan.Net.Unmetered) {
                // Chose to wait for Wi-Fi: the pack waits too.
                _state.value = QuickStartState.Working(0, waitingForWifi = true)
                waitForWifi(app)
            }
            OnDevicePack.download()
            // A download already running (started from the pack screen) returns at once: wait for it to end.
            val packEnd = OnDevicePack.state.first { it !is PackState.Downloading && it !is PackState.Verifying && it !is PackState.Checking }
            watch.cancel()
            if (packEnd !is PackState.Ready) return fail(QuickStartPlan.Problem.PackFailed)
        }

        if (!modelInstalled) {
            store.download(model, hfToken = null, wifiOnly = wifiOnly)
            val end = store.progress(model.id).first { s ->
                _state.value = when (s) {
                    is DownloadState.Running -> QuickStartState.Working(QuickStartPlan.percent(packTotal, packTotal, s.downloadedBytes, s.totalBytes.takeIf { it > 0 } ?: modelTotal))
                    DownloadState.Queued -> QuickStartState.Working(QuickStartPlan.percent(packTotal, packTotal, 0, modelTotal), waitingForWifi = wifiOnly && net(app) != QuickStartPlan.Net.Unmetered)
                    DownloadState.Verifying -> QuickStartState.Working(99)
                    else -> _state.value
                }
                s is DownloadState.Done || s is DownloadState.Failed
            }
            if (end !is DownloadState.Done) return fail(QuickStartPlan.Problem.ModelFailed)
        }
        graph.settings.setSelection(EngineSelection.Local(model.id))
        _state.value = QuickStartState.Done
    }

    private fun fail(problem: QuickStartPlan.Problem) {
        _state.value = QuickStartState.Failed(problem)
    }

    private suspend fun waitForWifi(app: Context) {
        while (net(app) != QuickStartPlan.Net.Unmetered) kotlinx.coroutines.delay(5_000)
    }

    private fun ramGb(app: Context): Int {
        val mem = android.app.ActivityManager.MemoryInfo()
        app.getSystemService(android.app.ActivityManager::class.java)?.getMemoryInfo(mem)
        return atom.app.ui.common.marketedRamGb(mem.totalMem)
    }

    private fun net(app: Context): QuickStartPlan.Net {
        val cm = app.getSystemService(ConnectivityManager::class.java) ?: return QuickStartPlan.Net.None
        val caps = cm.activeNetwork?.let { cm.getNetworkCapabilities(it) } ?: return QuickStartPlan.Net.None
        if (!caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) return QuickStartPlan.Net.None
        return if (caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)) QuickStartPlan.Net.Unmetered else QuickStartPlan.Net.Metered
    }

    private fun freeBytes(app: Context): Long = runCatching { StatFs(app.filesDir.path).availableBytes }.getOrDefault(Long.MAX_VALUE)
}
