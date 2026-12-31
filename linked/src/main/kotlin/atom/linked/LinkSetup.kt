package atom.linked

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject

/**
 * An AI provider as the phone has it set up, for "Copy my AI setup" (`atom/setup`, sent by the phone on a linked
 * connection after the person taps the button): where it is, how to talk to it, the model and the person's key.
 * Never in a log: [toString] leaves the key out.
 */
@Serializable
data class SetupProvider(
    val id: String,
    val name: String,
    val wire: String,
    val baseUrl: String,
    val family: String,
    val model: String = "",
    val key: String = "",
) {
    override fun toString(): String = "SetupProvider($id, model=$model)"

    fun valid(): Boolean = id.length in 1..64 && name.length in 1..80 && wire.length in 1..40 &&
        baseUrl.length in 8..300 && (baseUrl.startsWith("https://") || baseUrl.startsWith("http://")) &&
        family.length <= 64 && model.length <= 200 && key.length <= MAX_KEY && key.none { it == '\n' || it == '\r' }

    companion object {
        const val MAX_KEY = 4096
    }
}

/**
 * What the phone sends: the AI the person chose for ATOM ([chosen], null when the phone answers with its offline model)
 * and the other providers it has a key for, so the computer can switch without asking again. [offlineModel] names the
 * phone's offline model when that is the chosen one.
 */
@Serializable
data class LinkSetup(
    val v: Int = VERSION,
    val chosen: SetupProvider? = null,
    val others: List<SetupProvider> = emptyList(),
    val offlineModel: String? = null,
) {
    override fun toString(): String = "LinkSetup(chosen=$chosen, others=${others.map { it.id }}, offline=$offlineModel)"

    fun toJson(): JsonObject = json.encodeToJsonElement(serializer(), this).jsonObject

    companion object {
        const val VERSION = 1
        const val MAX_OTHERS = 30
        private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

        /** The setup in [o], or a [LinkException] saying what is wrong. Anything outside the limits is refused. */
        fun fromJson(o: JsonObject): LinkSetup {
            val s = runCatching { json.decodeFromJsonElement(serializer(), o) }.getOrElse { throw LinkException("The AI setup could not be read.") }
            if (s.v != VERSION) throw LinkException("This AI setup is from a newer ATOM; update ATOM on this computer.")
            if (s.others.size > MAX_OTHERS) throw LinkException("Too many providers in the AI setup.")
            if (s.chosen?.valid() == false || s.others.any { !it.valid() }) throw LinkException("The AI setup has a provider ATOM cannot use.")
            if ((s.offlineModel?.length ?: 0) > 200) throw LinkException("The AI setup could not be read.")
            return s
        }
    }
}
