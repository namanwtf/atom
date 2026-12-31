package atom.app.linked

import android.content.Context
import atom.app.data.EngineSelection
import atom.app.data.ModelRole
import atom.app.data.ProviderStore
import atom.app.graph
import atom.linked.LinkSetup
import atom.linked.SetupProvider
import atom.llm.cloud.AuthMethod
import atom.llm.cloud.ProviderConfig

/**
 * "Copy my AI setup": what this phone sends a linked computer when the person taps the button, so the computer uses
 * the same AI, model and keys without typing anything. Only providers signed in with a key are copied; account
 * sign-ins (ChatGPT, Grok) stay on the phone. It goes over the linked connection, which is encrypted end to end and
 * pinned to that computer's key, and is never shown to an AI.
 */
object LinkedSetup {
    suspend fun build(context: Context): LinkSetup {
        val app = context.applicationContext
        val graph = app.graph
        val providers = ProviderStore.get(app).all().filter { it.enabled && it.auth == AuthMethod.ApiKey }

        suspend fun spec(c: ProviderConfig, model: String, baseUrl: String? = null): SetupProvider? {
            val key = graph.vault.apiKey(c.id)?.trim()?.takeIf { it.isNotEmpty() } ?: return null
            return SetupProvider(
                id = c.id.take(64),
                name = c.displayName.ifBlank { c.id }.take(80),
                wire = c.wire.name,
                baseUrl = (baseUrl ?: c.baseUrl).trim().trimEnd('/'),
                family = c.family.take(64),
                model = model.take(200),
                key = key,
            ).takeIf { it.valid() }
        }

        val selection = runCatching { graph.modelRoles.resolve(ModelRole.Assistant, null) }.getOrNull()
        val chosen = (selection as? EngineSelection.Cloud)?.let { c ->
            providers.firstOrNull { it.id == c.providerId }?.let { spec(it, c.model, c.baseUrl) }
        }
        val offline = (selection as? EngineSelection.Local)?.let { runCatching { graph.modelInfo.modelName(it) }.getOrNull() ?: "offline model" }
        val others = providers.filter { it.id != chosen?.id }.mapNotNull { spec(it, it.primaryModel) }.take(LinkSetup.MAX_OTHERS)
        return LinkSetup(chosen = chosen, others = others, offlineModel = offline?.take(200))
    }
}
