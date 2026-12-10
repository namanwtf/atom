package atom.app.today

import atom.core.llm.ChatMessage
import atom.core.llm.LlmRequest
import atom.core.llm.ReasoningEffort
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/** One line of the day's story: what needs the user, and the app it came from. */
data class StoryLine(val app: String, val text: String, val packageName: String? = null)

/**
 * "Your day so far": the user's model reads what came in today from every app (a work app, Slack, WhatsApp, mail),
 * the calendar and missed calls, and writes the few things that need the user, most important first. Only when the
 * user has switched it on, since the notifications go to the model's provider.
 *
 * Building the request, reading the reply and deciding when to write it again are plain Kotlin, so they are
 * unit-tested; [DayStories] makes the call.
 */
object DayStory {
    const val MAX_LINES = 5
    /** Written again at most this often, and only when something new came in. */
    const val MIN_GAP_MS = 20 * 60_000L
    private const val MAX_NOTICES = 150
    private const val MAX_NOTICE_CHARS = 220
    private const val MAX_INPUT_CHARS = 14_000
    private const val DAY_MS = 24 * 3_600_000L

    /** Whether a new story is due: none yet, or something came in after it and it is at least [MIN_GAP_MS] old. */
    fun due(now: Long, writtenAt: Long, basis: Long, newest: Long?, force: Boolean = false): Boolean {
        if (newest == null) return false
        if (force || writtenAt <= 0L) return true
        return newest > basis && now - writtenAt >= MIN_GAP_MS
    }

    /** What the model reads: today's events, missed calls and the day's notifications, newest first. */
    fun input(i: TodayInputs, codeOf: (String) -> String? = { null }): String {
        val clock = DateTimeFormatter.ofPattern("HH:mm", Locale.US)
        fun t(ms: Long) = Instant.ofEpochMilli(ms).atZone(i.zone).format(clock)
        val sb = StringBuilder()
        sb.append("Now: ").append(TodayFormat.day(i.now, i.zone)).append(", ").append(t(i.now)).append('\n')
        val model = TodayBuilder.build(i, codeOf)
        if (model.nextUp.isNotEmpty()) {
            sb.append("\nCalendar today:\n")
            model.nextUp.forEach { e -> sb.append("- ").append(if (e.allDay) "all day" else t(e.begin)).append(" ").append(e.title).append('\n') }
        }
        if (model.missedCalls.isNotEmpty()) {
            sb.append("\nMissed calls:\n")
            model.missedCalls.forEach { c -> sb.append("- ").append(t(c.at)).append(" ").append(c.who).append(if (c.count > 1) " (${c.count} times)" else "").append('\n') }
        }
        val notices = i.notices.orEmpty()
            .filter { it.postedAt in (i.now - DAY_MS)..i.now && !TodayBuilder.isNoise(it.packageName, it.category) }
            .filter { it.title.isNotBlank() || it.text.isNotBlank() }
            .sortedByDescending { it.postedAt }
            .distinctBy { Triple(it.packageName, it.title.trim(), it.text.trim()) }
            .take(MAX_NOTICES)
        if (notices.isNotEmpty()) {
            sb.append("\nNotifications from the last 24 hours (newest first; time · app · from or title: text):\n")
            for (n in notices) {
                val who = n.conversation?.takeIf { it.isNotBlank() && it != n.title }?.let { "$it, ${n.title}" } ?: n.title
                val text = hideCodes(n.text.lines().map { it.trim() }.filter { it.isNotEmpty() }.joinToString(" / "), codeOf)
                val line = "- ${t(n.postedAt)} · ${n.appLabel.ifBlank { n.packageName }} · ${who.trim()}: $text"
                if (sb.length + line.length > MAX_INPUT_CHARS) break
                sb.append(line.take(MAX_NOTICE_CHARS)).append('\n')
            }
        }
        return sb.toString()
    }

    fun request(model: String, input: String, reasoning: ReasoningEffort?, thinks: Boolean): LlmRequest = LlmRequest(
        model = model,
        // The task comes again after the data, with the answer's shape: small models otherwise copy the list back.
        messages = listOf(ChatMessage.system(INSTRUCTIONS), ChatMessage.user(input.trimEnd() + "\n\n" + TASK)),
        maxOutputTokens = if (thinks) 1_200 else 400,
        temperature = 0.3,
        reasoning = reasoning,
    )

    /**
     * The lines of [raw], at most [MAX_LINES]; empty for "NOTHING"; null when the model wrote something that has no
     * readable line (so the kept story stays and Today says it could not be written, instead of "nothing").
     * The usual form is "[App] text"; small models also write "App: text", "**App** - text" or "(App) text", which
     * are taken when App is one of the apps in the input. The app name is matched to the package of a notification
     * from that app, so a line can open it.
     */
    fun parse(raw: String, notices: List<ChatNotice>?): List<StoryLine>? {
        val text = THINK.replace(raw, "").trim()
        val bare = text.trimEnd('.', '!').trim()
        if (bare.isEmpty()) return null
        if (bare.equals("NOTHING", ignoreCase = true) || NOTHING_SAID.matches(bare)) return emptyList()
        val byLabel = notices.orEmpty().associate { it.appLabel.lowercase() to it.packageName }
        val known = byLabel.keys + OWN_SOURCES
        val lines = text.lineSequence()
            .map { LEAD.replace(it.replace("**", "").replace("__", "").trim(), "").trim() }
            .mapNotNull { line ->
                BRACKET.find(line)?.let { it.groupValues[1].trim() to it.groupValues[2] }
                    ?: NAMED.find(line)?.takeIf { it.groupValues[1].trim().lowercase() in known }?.let { it.groupValues[1].trim() to it.groupValues[2] }
            }
            .map { (app, body) -> StoryLine(app, body.trim().trim('*').trim(), byLabel[app.lowercase()]) }
            .filter { it.text.isNotBlank() && it.app.isNotBlank() && !it.app.equals("App name", ignoreCase = true) }
            .distinctBy { it.text.lowercase() }
            .take(MAX_LINES)
            .toList()
        return lines.ifEmpty { null }
    }

    private fun hideCodes(text: String, codeOf: (String) -> String?): String {
        val code = codeOf(text) ?: return text
        return if (code in text) text.replace(code, "••••") else text
    }

    private val THINK = Regex("<think>[\\s\\S]*?</think>", RegexOption.IGNORE_CASE)
    private val LEAD = Regex("^(?:[-*•·]|\\d{1,2}[.)])\\s*")
    private val BRACKET = Regex("^[\\[(]([^\\])]{1,40})[\\])]\\s*(?:\\(\\d+\\))?\\s*[:\\-–—]?\\s*(.+)$")
    private val NAMED = Regex("^([^:\\-–—\\[\\]()]{1,40}?)\\s*(?:\\(\\d+\\))?\\s*[:\\-–—]\\s+(.+)$")
    private val NOTHING_SAID = Regex("^nothing\\b.{0,60}$", RegexOption.IGNORE_CASE)
    private val OWN_SOURCES = setOf("calendar", "phone", "calls", "missed calls", "missed call")

    private val TASK = """
        ---
        Do not copy the list above. Write only the 2 to 5 things that need me, one per line, each starting with the
        app name in square brackets, like:
        [App name] Who wants what, and what I should do.
        If nothing needs me, write NOTHING.
    """.trimIndent()

    private val INSTRUCTIONS = """
        You are ATOM, the user's phone assistant. Below is what reached their phone today: calendar, missed calls and
        notifications from every app (work apps, chats, mail, deliveries, banks).
        Write the few things that need the user now, most important first: people waiting for a reply, requests and
        approvals at work, plans and changes to them, deadlines, deliveries, money that moved. Merge items about the
        same thing. Leave out ads, news, games, social media likes, system notices and anything already finished.
        Write 2 to 5 lines, each: [App name] what it is and what the user may need to do, under 18 words, in the
        language most of the notifications use. Use the app name exactly as given. Never repeat a one-time code or
        password. If nothing needs the user, reply NOTHING.
    """.trimIndent()
}
