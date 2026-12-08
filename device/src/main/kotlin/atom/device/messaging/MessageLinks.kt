package atom.device.messaging

import java.net.URLEncoder

/**
 * The links that open a messaging app on a chat with the text already typed, as plain strings so they are
 * unit-tested; the tool turns them into intents. SMS goes to the default SMS app (`smsto:` plus the `sms_body`
 * extra), WhatsApp through its click-to-chat link, Telegram through its `tg://msg` link (best effort: some versions
 * open the chat without the text, which the tool then types).
 */
internal object MessageLinks {
    /** The apps send_message knows, with the packages that handle them (first installed one wins). */
    enum class App(val id: String, val label: String, val packages: List<String>) {
        Sms("sms", "SMS", emptyList()),
        WhatsApp("whatsapp", "WhatsApp", listOf("com.whatsapp", "com.whatsapp.w4b")),
        Telegram("telegram", "Telegram", listOf("org.telegram.messenger", "org.telegram.messenger.web")),
    }

    /** The extra the default SMS app reads the message from. */
    const val SMS_BODY = "sms_body"

    /** [name] as one of [App], accepting common spellings ("WhatsApp", "whats app", "text", "tg"); null if unknown. */
    fun app(name: String?): App? {
        val n = name?.lowercase()?.filter { it.isLetter() }.orEmpty()
        return when (n) {
            "", "sms", "mms", "text", "texts", "textmessage", "message", "messages", "googlemessages", "samsungmessages" -> App.Sms
            "whatsapp", "wa", "whatsappbusiness" -> App.WhatsApp
            "telegram", "tg" -> App.Telegram
            else -> null
        }
    }

    /** `smsto:<number>`, the number cleaned to digits and a leading "+". */
    fun sms(number: String): String = "smsto:" + PhoneNumbers.clean(number)

    /** WhatsApp's click-to-chat link; [digits] is the international number without "+". */
    fun whatsApp(digits: String, text: String): String =
        "https://api.whatsapp.com/send?phone=" + digits.filter { it in '0'..'9' } + "&text=" + encode(text)

    /** Telegram's message link for [international] ("+447700900123"). */
    fun telegram(international: String, text: String): String =
        "tg://msg?to=" + encode(PhoneNumbers.clean(international)) + "&text=" + encode(text)

    /** Percent-encoding for a query value: spaces as %20 (apps show a "+" literally), UTF-8. */
    fun encode(s: String): String = URLEncoder.encode(s, "UTF-8").replace("+", "%20")
}
