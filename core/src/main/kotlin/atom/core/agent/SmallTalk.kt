package atom.core.agent

/**
 * A first message that is only a greeting or thanks ("hi", "hello ATOM", "good morning", "thanks!"). It needs no phone
 * tool, so it goes to the model with a short prompt and no tools: a few hundred tokens instead of the whole agent
 * prompt and tool list (about 7,000), which a small model on a phone or a slow runner reads for minutes before the
 * first word. The answer still comes from the model the user chose. Only the first message of a conversation: later
 * ones keep the full prompt the conversation already uses. Pure, so it is unit-tested.
 */
object SmallTalk {
    /** Longest greeting, in words. */
    private const val MAX_WORDS = 6

    private val PHRASE = Regex(
        """^(?:(?:hi|hii+|hiya|hello|helo|hey|heya|hey there|yo|howdy|greetings|sup|wassup|what'?s up|good (?:morning|afternoon|evening|night|day)|""" +
            """morning|evening|gm|thanks|thank you|thank you so much|thanks a lot|thx|ty|cheers|ok|okay|cool|nice|great|awesome|bye|goodbye|""" +
            """see you|see ya|good job|well done|how are you|how are you doing|how'?s it going|how do you do|nice to meet you|""" +
            """hola|buenos d[ií]as|buenas|gracias|ol[aá]|oi|obrigad[oa]|bonjour|salut|merci|hallo|guten (?:morgen|tag|abend)|danke|ciao|""" +
            """namaste|namaskar|shukriya|dhanyavaad|नमस्ते|धन्यवाद|शुक्रिया)""" +
            """(?:\s+(?:there|atom|again|friend|mate|so much|a lot|you|all|everyone))*[\s,]*)+$""",
    )

    private val NOISE = Regex("""[\p{P}\p{S}\p{Cs}\uFE0F]+""")

    /** True when [text] is only a greeting, thanks or goodbye, with nothing to do. */
    fun matches(text: String): Boolean {
        val t = text.lowercase().replace("’", "").replace("'", "").replace(NOISE, " ").replace(Regex("""\s+"""), " ").trim()
        if (t.isEmpty() || t.split(' ').size > MAX_WORDS) return false
        return PHRASE.matches(t)
    }

    /** The whole system prompt for such a message; [today] is the date line. */
    fun systemPrompt(today: String): String = "$PROMPT\nToday is $today."

    private val PROMPT = """
        You are ATOM, the assistant on the user's Android phone. When asked, you can open apps, work the screen, change
        settings, set alarms and reminders, send messages and search the web.
        The user just greeted you or said thanks. Reply warmly in one or two short sentences, in the user's language, and
        offer help if it fits. Do not list everything you can do.
    """.trimIndent()
}
