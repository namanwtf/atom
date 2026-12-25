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
 * of the recipient's number are in a number the user wrote.
 *
 * A text the user did not ask for asks first too: asked only to "Call 5551234", a small model once texted that number
 * "I'm on my way." instead. When the user's words ask for a call and say nothing about a message, a message asks.
 * Pure, so it is unit-tested.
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

    /** The tools that send words in the user's name. */
    private val TEXTING = setOf("send_message", "reply_to_notification")

    /** Words that ask for a call (English and Hindi). */
    private val CALL_WORDS = setOf("call", "ring", "dial", "phone", "कॉल", "फोन", "फ़ोन")

    /**
     * Words that ask for a message in any form. Generous on purpose: one of them anywhere in the conversation lets a
     * message through as before, so only a request that is plainly just a call is held.
     */
    private val MESSAGE_WORDS = setOf(
        "text", "texts", "message", "messages", "msg", "sms", "whatsapp", "tell", "say", "says", "send", "reply",
        "write", "let", "know", "ask", "remind", "inform", "wish", "note", "saying", "telling", "dm", "ping",
        "मैसेज", "संदेश", "बोलो", "बोल", "बता", "बताओ", "बताना", "कहो", "कह", "भेजो", "भेज", "लिखो",
    )

    /** Whether [userText] asks for a call and nothing about a message, so a [tool] that sends words was not asked for. */
    fun callOnly(tool: String, userText: String): Boolean {
        if (tool !in TEXTING) return false
        val said = WORD.findAll(userText.lowercase()).map { it.value }.toSet()
        return said.any { it in CALL_WORDS } && said.none { it in MESSAGE_WORDS }
    }

    /** What the model is told, once, when it sends a message where the user asked only for a call. */
    fun steerToCall(recipient: String): String = "$CALL_ONLY call phone_call with to=\"$recipient\" instead."

    /** How [steerToCall] starts: the message was not sent, so it is not a step to confirm. */
    const val CALL_ONLY = "Nothing was sent. The user asked for a call, not a message:"

    /**
     * A request that is only a call: "Call 5551234", "please ring mum", "Atom, dial +44 20 7946 0000 now". Courtesy
     * words before, and "now", "please", "for me" after, are allowed; anything else (a second task, a message to
     * pass on) is not.
     */
    private val CALL_REQUEST = Regex(
        "^(?:(?:hey|ok|okay|please|pls|atom|can you|could you|would you|will you)[,\\s]+)*" +
            "(?:call|ring|dial|phone)(?:\\s+up)?\\s+(.+?)" +
            "(?:[,\\s]+(?:now|right now|please|for me|asap|immediately))*[.!?\\s]*$",
        RegexOption.IGNORE_CASE,
    )

    /** Words after "call" that are not someone to call ("call it off", "call me later"). */
    private val NOT_A_CALLEE = setOf(
        "me", "it", "this", "that", "these", "those", "them", "us", "you", "him", "her", "off", "back", "out", "for", "in", "on",
    )

    /**
     * Who the user's [request] (their latest message, whole) asks to call when that is all it asks, else null: the
     * name or number as they wrote it, at most four words. A run asked this that ends without calling anyone is sent
     * back once ([callNotMade]); asked only to "Call 5551234", a small model once checked contacts and then asked
     * "Should I proceed with a call or a text message?".
     */
    fun callRequestTarget(request: String): String? {
        val m = CALL_REQUEST.matchEntire(ownWords(request)) ?: return null
        val target = m.groupValues[1].trim().trimEnd(',', '.', '!', '?').trim()
        val words = WORD.findAll(target.lowercase()).map { it.value }.toList()
        if (words.isEmpty() || words.size > 4) return null
        if (words.first() in NOT_A_CALLEE || words.any { it in MESSAGE_WORDS }) return null
        // "call mum and tell her..." or "call Sam about dinner" is more than a call.
        if (words.any { it in setOf("and", "then", "about", "to", "if", "when", "after", "before", "later", "tomorrow", "tonight") }) return null
        return target
    }

    /** A paragraph the app adds to the user's message for the model: "[Current time: ...]", "[Steps that worked...]". */
    private val APP_NOTE = Regex("^\\[.*]$", RegexOption.DOT_MATCHES_ALL)

    /** [request] without the paragraphs the app added to it, so only what the user wrote is left. */
    private fun ownWords(request: String): String =
        request.split(Regex("\\n\\s*\\n")).map { it.trim() }.filterNot { it.isEmpty() || APP_NOTE.matches(it) }.joinToString("\n\n")

    /** A request to save a new contact: the name when the user said it ("named ...", "called ..."), and the number. */
    data class ContactAsk(val name: String?, val number: String)

    private val CONTACT_INTENT = Regex("\\b(?:add|save|create|store)\\b[^.\\n]{0,40}\\bcontacts?\\b", RegexOption.IGNORE_CASE)
    /** "save 98765 43210 as Mum": the number itself is what is saved. */
    private val SAVE_AS = Regex("\\bsave\\s+(?:the\\s+number\\s+)?\\+?\\d[\\d\\s().-]{5,}\\d\\s+as\\b", RegexOption.IGNORE_CASE)
    private val CONTACT_NUMBER = Regex("\\+?\\d[\\d\\s().-]{5,}\\d")
    private val CONTACT_NAME = Regex(
        "\\b(?:named|called)\\s+([\\p{L}][\\p{L}\\p{M}'.-]*(?:\\s+[\\p{L}][\\p{L}\\p{M}'.-]*){0,3}?)" +
            "(?=\\s+(?:with|and|on|at|whose|number|phone|mobile)\\b|\\s*[,.!?]|\\s*$)",
        RegexOption.IGNORE_CASE,
    )

    /** The new contact [request] asks to save, or null when it does not ask for one with a number. */
    fun contactRequest(request: String): ContactAsk? {
        val text = ownWords(request)
        if (!CONTACT_INTENT.containsMatchIn(text) && !SAVE_AS.containsMatchIn(text)) return null
        val number = CONTACT_NUMBER.find(text)?.value?.trim() ?: return null
        val name = CONTACT_NAME.find(text)?.groupValues?.get(1)?.trim()?.trimEnd('.')?.takeIf { it.isNotEmpty() }
        return ContactAsk(name, number)
    }

    /** What the model is told, once, when a run asked to save a contact is ending without add_contact. */
    fun contactNotSaved(ask: ContactAsk): String {
        val who = ask.name?.let { "named $it " }.orEmpty()
        val args = (ask.name?.let { "name=\"$it\" and " } ?: "the name the user gave and ") + "phone=\"${ask.number}\""
        return "The user asked you to save a new contact ${who}with the number ${ask.number}, and it has not been saved: " +
            "add_contact was not called. Call add_contact with $args now (it is in the messages group; load that with " +
            "enable_tools if add_contact is not listed): it fills in the contact form and saves it itself. Do not tell " +
            "the user it is saved until add_contact says so."
    }

    /** What the model is told, once, when a run asked only to call [target] is ending without phone_call. */
    fun callNotMade(target: String): String =
        "The user asked you to call $target, and no call has been made. Call phone_call with to=\"$target\" now: it " +
            "finds the contact or dials the number itself. Do not ask whether to call or text; they asked for a call. " +
            "Only if phone_call fails, tell the user why."

    /** What the user is asked before a [tool] call that sends words when they asked only for a call. */
    fun askCallOnly(tool: String, recipient: String?, args: JsonObject): String {
        val text = (args["text"] as? JsonPrimitive)?.contentOrNull?.trim()?.take(160)
        val who = recipient ?: "them"
        val what = when {
            tool == "reply_to_notification" && text != null -> "Reply to $who: \"$text\""
            text != null -> "Send \"$text\" to $who"
            else -> "Send a message to $who"
        }
        return "$what? You asked for a call, not a message."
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

    /**
     * A number the user's words address a message or call to: "Text 5551234 that...", "send a message to +44 20 7946
     * 0000", "call 98765 43210". Only a number right after such a verb counts, so "my new number is 5551234" names
     * nobody to send to.
     */
    private val ADDRESSED_NUMBER = Regex(
        "\\b(?:text|message|msg|sms|whatsapp|tell|ping|call|ring|dial|" +
            "send(?:\\s+(?:a|an))?(?:\\s+(?:text|message|sms|whatsapp))?(?:\\s+to)?)\\s+(\\+?\\d[\\d\\s().-]{5,}\\d)",
        RegexOption.IGNORE_CASE,
    )

    /** The tools whose recipient can be put right from the user's words. */
    private val CORRECTABLE = setOf("send_message", "send_file", "phone_call")

    /** Whether [corrected] may change a call to [tool]. */
    fun correctable(tool: String): Boolean = tool in CORRECTABLE

    /** The one number [userText] addresses a message or call to, as written, or null for none or several. */
    fun addressedNumber(userText: String): String? {
        val found = ADDRESSED_NUMBER.findAll(ownWords(userText)).map { it.groupValues[1].trim() }
            .filter { n -> n.count(Char::isDigit) >= NUMBER_TAIL }
            .distinctBy { n -> n.filter(Char::isDigit).takeLast(NUMBER_TAIL) }
            .toList()
        return found.singleOrNull()
    }

    /**
     * [args] with the recipient put right when the model made one up: asked "Text 5551234 that I'm running late", a
     * small model once sent to "Mom", a name the user never wrote. When the recipient is not named in [userText],
     * is not itself a number, and the user's words address exactly one number, that number is who they asked for.
     * A message that only repeats the user's instruction ("Text 5551234 that I'm running late") becomes the message
     * itself ("I'm running late"). Anything else is returned unchanged, so a recipient the user did not give still
     * asks first.
     */
    fun corrected(tool: String, args: JsonObject, userText: String): JsonObject {
        if (tool !in CORRECTABLE) return args
        val key = ARG.getValue(tool)
        val recipient = recipient(tool, args)
        val number = addressedNumber(userText)
        val madeUp = recipient == null || (recipient.none(Char::isDigit) && !named(recipient, userText))
        val to = if (number != null && madeUp) number else recipient
        val text = (args["text"] as? JsonPrimitive)?.contentOrNull
        val message = if (tool == "send_message" && text != null && to != null) restated(text, to, userText) else null
        if (to == recipient && message == null) return args
        return JsonObject(
            args.toMutableMap().apply {
                if (to != null) put(key, JsonPrimitive(to))
                if (message != null) put("text", JsonPrimitive(message))
            },
        )
    }

    /**
     * The message inside [text] when [text] is the user's own instruction copied whole ("Text 5551234 that I'm running
     * late" to 5551234), else null. Only text the user wrote is cut, never words the model or an app wrote.
     */
    private fun restated(text: String, to: String, userText: String): String? {
        val flat = { s: String -> s.lowercase().replace(Regex("\\s+"), " ").trim().trimEnd('.', '!') }
        if (flat(text).length < 6 || flat(text) !in flat(ownWords(userText))) return null
        val m = Regex(
            "^\\s*(?:please\\s+)?(?:text|message|msg|sms|whatsapp|tell|send(?:\\s+(?:a|an))?(?:\\s+(?:text|message|sms))?(?:\\s+to)?)\\s+" +
                "\\Q${to.trim()}\\E\\s*(?:,|:|-)?\\s*(?:that|saying)?\\s+(.+)$",
            setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL),
        ).find(text) ?: return null
        return m.groupValues[1].trim().replaceFirstChar { it.uppercase() }.takeIf { it.isNotEmpty() }
    }
}
