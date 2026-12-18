package atom.voice.live

import atom.core.llm.ToolSpec
import kotlinx.serialization.json.JsonObject

/** One message from a real-time voice model, as a Live session needs it. */
sealed interface LiveEvent {
    data object Ready : LiveEvent
    class Speech(val pcm: ByteArray) : LiveEvent
    data object Interrupted : LiveEvent
    data object TurnDone : LiveEvent
    class Heard(val text: String) : LiveEvent
    class Said(val text: String) : LiveEvent
    class Call(val id: String, val name: String, val args: JsonObject) : LiveEvent
    class Cancelled(val ids: List<String>) : LiveEvent
    data object GoingAway : LiveEvent

    /** The server reported a problem; [fatal] ends the session. */
    class Problem(val message: String, val fatal: Boolean) : LiveEvent
}

/**
 * A real-time voice model's wire format: pure JSON in and out, so each one is tested without a phone or a key.
 * The session does the rest (socket, microphone, speaker, screen, tools) the same way for all of them.
 */
interface LiveProtocol {
    /** The provider whose chat key opens it ("gemini", "openai"). */
    val provider: String
    val inputRate: Int
    val outputRate: Int

    /** How often a changed screen may be sent: models that keep every picture in context get fewer. */
    val frameEveryMs: Long

    /** The socket address (https form) and the headers that carry the key. */
    fun socketUrl(model: String): String
    fun headers(key: String): Map<String, String>

    fun setup(model: String, instructions: String, tools: List<ToolSpec>): List<JsonObject>
    fun audio(pcm16: ByteArray): JsonObject
    fun frame(jpeg: ByteArray): JsonObject
    fun note(text: String): JsonObject
    fun toolResponse(id: String, name: String, result: String, isError: Boolean): List<JsonObject>
    fun parse(message: JsonObject): List<LiveEvent>
}
