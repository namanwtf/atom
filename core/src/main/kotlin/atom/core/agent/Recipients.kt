package atom.core.agent

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * A message, a file or a call goes out in one step only to someone the user named. "Text Mom I'm running late" sends
 * at once; a model that decides on its own to text, reply to or call someone the user never mentioned (a small model
 * once read "Reply with just the word TWO" as "reply to that notification") asks the user first.
 *
 * Named means: a word of the recipient's name is a word the user wrote in this conversation, or the last seven digits
 * of the recipient's number are in a number the user wrote. Pure, so it is unit-tested.
 */
internal object Recipients {
    /** The tools that reach a person, and the argument that names who. */
    private val ARG = mapOf(
        "send_message" to "to",
        "send_file" to "to",
        "phone_call" to "to",
        "reply_to_notification" to "from",
    )

    private val WORD = Regex("[\\p{L}\\p{M}\\p{N}]+")
    private val DIGITS = Regex("\\d+")
    private val NUMBER_SEPARATORS = Regex("[\\s().+-]")
    private const val NUMBER_TAIL = 7

    /** Words that name no one by themselves ("my wife", "the family group"). */
    private val FILLER = setOf("my", "the", "a", "an", "to", "and", "of", "group", "chat", "contact", "number", "on", "in")

    /** Who the call with [args] reaches, or null when [tool] reaches no one. */
    fun recipient(tool: String, args: JsonObject): String? =
        ARG[tool]?.let { (args[it] as? JsonPrimitive)?.contentOrNull?.trim() }?.takeIf { it.isNotEmpty() }

    /** Whether the user named [recipient] in [userText] (what the user wrote in this conversation). */
    fun named(recipient: String, userText: String): Boolean {
        val digits = recipient.filter(Char::isDigit)
        if (digits.length >= 5 && recipient.none(Char::isLetter)) {
            val tail = digits.takeLast(NUMBER_TAIL)
            return DIGITS.findAll(userText.replace(NUMBER_SEPARATORS, "")).any { it.value.length >= tail.length && it.value.endsWith(tail) }
        }
        val said = WORD.findAll(userText.lowercase()).map { it.value }.toSet()
        return WORD.findAll(recipient.lowercase()).map { it.value }.filter { it.length >= 2 && it !in FILLER }.any { it in said }
    }

    /** What the user is asked before a [tool] call to [recipient] they did not name. */
    fun ask(tool: String, recipient: String, args: JsonObject): String {
        val text = (args["text"] as? JsonPrimitive)?.contentOrNull?.trim()?.take(160)
        val what = when (tool) {
            "phone_call" -> "Call $recipient"
            "send_file" -> "Send a file to $recipient"
            "reply_to_notification" -> if (text != null) "Reply to $recipient: \"$text\"" else "Reply to $recipient"
            else -> if (text != null) "Send \"$text\" to $recipient" else "Send a message to $recipient"
        }
        return "$what? You did not name them in your request."
    }
}
