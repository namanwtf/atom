package atom.app.link

import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Binder
import android.os.IBinder
import android.os.ParcelFileDescriptor
import atom.app.data.EngineSelection
import atom.app.data.ModelRole
import atom.app.engine.RoutedEngine
import atom.app.graph
import atom.core.llm.ChatMessage
import atom.core.llm.LlmEvent
import atom.core.llm.LlmRequest
import atom.core.llm.ReasoningEffort
import atom.core.llm.ReasoningSupport
import io.github.namanwtf.cosmos.ICosmosProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withTimeoutOrNull

/**
 * ATOM's Cosmos Link service: other apps of the suite (Engram first) bind it and hand ATOM text to turn into text with the
 * model the person picked ([CosmosAi]). Every call is checked: the calling app is read from the system and must be one the
 * person allowed ([LinkCallers]). It does nothing in the background: the model runs only for a request, and nothing of the
 * request or the answer is kept. ATOM serves no files itself ([ICosmosProvider.open] answers null); to read a picture for
 * an app of the suite, it fetches that app's file once ([LinkReader]).
 */
class CosmosLinkService : Service() {
    private val binder = object : ICosmosProvider.Stub() {
        override fun call(request: String?): String {
            val app = applicationContext
            val caller = LinkCallers.identify(app, Binder.getCallingUid())
            return runBlocking(Dispatchers.IO + LinkServing(caller?.pkg.orEmpty())) {
                val backend = AtomAi(app)
                CosmosAi.handle(
                    raw = request.orEmpty(),
                    backend = backend,
                    version = runCatching { app.packageManager.getPackageInfo(app.packageName, 0).versionName }.getOrNull().orEmpty(),
                    allowed = { LinkCallers.check(app, caller) },
                    // The worker calls (agent.*) are for the apps of the suite only, known by their pinned key.
                    agent = caller?.takeIf { LinkCallers.pinned(app, it) }?.let { AgentLinkHost.worker(app, it.pkg, backend) },
                    suite = { if (caller == null || !LinkCallers.pinned(app, caller)) throw CosmosAi.notAllowed() },
                    log = { s -> caller?.let { LinkCallers.record(app, it.pkg, s) } },
                    // Reading pictures (ai.read_text) fetches the file from the caller's own service: suite apps only.
                    reader = caller?.takeIf { LinkCallers.pinned(app, it) }?.let { LinkReader(app, it) },
                )
            }
        }

        override fun open(uri: String?): ParcelFileDescriptor? = null
    }

    override fun onBind(intent: Intent?): IBinder = binder
}

/** [CosmosAi.Backend] over ATOM's own models: the person's chosen model, or an on-device one when the request must stay here. */
internal class AtomAi(private val app: Context) : CosmosAi.Backend {
    override suspend fun models(): List<CosmosAi.Model> {
        val chosen = chosen()?.let(::model)
        val local = app.graph.models.installed.value.map { CosmosAi.Model("local:" + it.id, it.name, onDevice = true) }
        return (listOfNotNull(chosen) + local).distinctBy { it.id }
    }

    override suspend fun generate(ask: CosmosAi.Ask, system: String, user: String): CosmosAi.Answer {
        val selection = if (ask.onDeviceOnly) {
            (chosen() as? EngineSelection.Local)
                ?: app.graph.models.installed.value.firstOrNull()?.let { EngineSelection.Local(it.id) }
                ?: throw CosmosAi.cloudRefused()
        } else {
            chosen() ?: throw CosmosAi.notAvailable()
        }
        if (!running.tryLock()) throw CosmosAi.busy()
        var routed: RoutedEngine? = null
        val graph = app.graph
        try {
            val engine = runCatching { graph.router.acquire(selection, hostedSearch = false) }.getOrNull()?.also { routed = it }
                ?: throw if (ask.onDeviceOnly) CosmosAi.cloudRefused() else CosmosAi.notAvailable()
            // A hot phone can route an on-device choice to the cloud; a request that must stay here is refused instead.
            if (ask.onDeviceOnly && !engine.onDevice) throw CosmosAi.cloudRefused()
            val chosenEffort = runCatching { graph.modelRoles.resolveReasoning(ModelRole.Assistant, selection, null) }.getOrNull()
            val effort = if (chosenEffort == null && ReasoningSupport.of(engine.reasoning.supported, engine.reasoning.levels).canDisable) {
                ReasoningEffort.Off
            } else {
                engine.snapReasoning(chosenEffort)
            }
            val thinks = effort != ReasoningEffort.Off && engine.reasoning.supported
            val budget = ask.maxChars / 3 + 64
            val request = LlmRequest(
                model = engine.model,
                messages = listOf(ChatMessage.system(system), ChatMessage.user(user)),
                maxOutputTokens = if (thinks) budget + 1_500 else budget,
                temperature = 0.2,
                reasoning = effort,
            )
            val text = withTimeoutOrNull(ask.deadlineMs) {
                val out = StringBuilder()
                engine.engine.stream(request).collect { if (it is LlmEvent.TextDelta) out.append(it.text) }
                out.toString()
            } ?: throw CosmosAi.timeout()
            if (text.isBlank()) throw CosmosAi.notAvailable()
            return CosmosAi.Answer(text, engine.label, engine.onDevice)
        } catch (r: CosmosAi.Refused) {
            throw r
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            throw CosmosAi.notAvailable()
        } finally {
            routed?.let { graph.router.release(it) }
            running.unlock()
        }
    }

    /** The model the person picked for ATOM, if it is still set up. */
    private suspend fun chosen(): EngineSelection? = runCatching { app.graph.modelRoles.resolve(ModelRole.Assistant, null) }.getOrNull()

    private fun model(s: EngineSelection): CosmosAi.Model = when (s) {
        is EngineSelection.Cloud -> CosmosAi.Model(
            "cloud:" + s.providerId + "/" + s.model, app.graph.modelInfo.modelName(s), onDevice = false,
            provider = app.graph.modelInfo.providerName(s),
        )
        is EngineSelection.Local -> CosmosAi.Model("local:" + s.installedModelId, app.graph.modelInfo.modelName(s), onDevice = true)
    }

    companion object {
        /** One request at a time across callers; another meanwhile is answered `busy`. */
        private val running = Mutex()
    }
}
