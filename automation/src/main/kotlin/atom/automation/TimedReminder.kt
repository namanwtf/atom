package atom.automation

import atom.automation.schedule.ScheduleText
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject

/**
 * Recognises, from the words alone, an automation sentence that is only a reminder at a clock time ("Every day at
 * 9am remind me to drink water", "Remind me at 6pm to call Mum", "When I wake up at 9:00 AM, remind me to drink
 * water"). Such a sentence is a scheduled task, and compiling it first costs a whole extra model round (minutes on a
 * small model) only to be turned back. Anything with an event, a condition or a phone step besides the reminder
 * returns null and is compiled as before.
 */
internal object TimedReminder {
    data class Found(
        val name: String,
        val schedule: String,
        val prompt: String,
        /** False when the sentence says neither how often nor which day: the arguments run once, at the next time. */
        val repeatKnown: Boolean,
        val clock: String,
    ) {
        val args: JsonObject
            get() = buildJsonObject {
                put("name", JsonPrimitive(name))
                put("schedule", JsonPrimitive(schedule))
                put("prompt", JsonPrimitive(prompt))
            }
    }

    private val I = RegexOption.IGNORE_CASE

    private val VERB = Regex("\\b(remind me|notify me|alert me|ping me|nudge me|send me a reminder|tell me)\\b", I)

    private val TIMES = listOf(
        Regex("\\b(?:at\\s+|by\\s+)?(\\d{1,2}(?:[:.]\\d{2})?\\s*[ap]\\.?\\s?m)\\.?(?![a-z])", I),
        Regex("\\b(?:at\\s+|by\\s+)?(\\d{1,2}:\\d{2})\\b", I),
        Regex("\\b(?:at\\s+)?(noon|midnight)\\b", I),
        Regex("\\bat\\s+(\\d{1,2})(?:\\s*o'?clock)?\\b(?!\\s*(?:%|percent|min|hour|[.:]\\d))", I),
    )

    private enum class Repeat { Daily, Weekdays, Weekends, Days, Today, Tomorrow }

    private val DAY = "(?:mon|tues?|wed(?:nes)?|thu(?:rs)?|fri|sat(?:ur)?|sun)(?:day)?s?"
    private val REPEATS = listOf(
        Repeat.Weekdays to Regex("\\b(?:on\\s+|every\\s+)?(?:weekdays|weekday|monday to friday|mon-fri)\\b", I),
        Repeat.Weekends to Regex("\\b(?:on\\s+|every\\s+)?weekends?\\b", I),
        Repeat.Days to Regex("\\b(?:every|on|each)\\s+($DAY(?:\\s*(?:,|and|&)\\s*$DAY)*)\\b", I),
        Repeat.Days to Regex("\\b((?:mon|tues|wednes|thurs|fri|satur|sun)days(?:\\s*(?:,|and|&)\\s*$DAY)*)\\b", I),
        Repeat.Daily to Regex(
            "\\b(?:every\\s*day|daily|each day|every (?:morning|evening|night|afternoon)|each (?:morning|evening|night))\\b",
            I,
        ),
        Repeat.Tomorrow to Regex("\\btomorrow(?: (?:morning|evening|night|afternoon))?\\b", I),
        Repeat.Today to Regex("\\b(?:today|tonight|this (?:morning|evening|afternoon))\\b", I),
    )

    /** Said with a clock time, these only place the time in the day; they are no event ATOM watches for. */
    private val WAKE = Regex("\\b(?:when|after|once) i (?:wake up|get up)\\b|\\b(?:in the (?:morning|evening|afternoon)|at night)\\b", I)

    private val LEAD_FILLER = Regex(
        "\\b(?:please|hey atom|atom|can you|could you|would you|will you|i want you to|i'd like you to|and|then|also|just|at|on)\\b",
        I,
    )

    /** In the reminder's own words: a condition or an event makes it an automation. */
    private val CONDITION = Regex("\\b(?:if|unless|when|whenever|while|as soon as|once i|after i|before i|until)\\b", I)

    /** A phone step besides the reminder ("... and turn on Do Not Disturb"): an automation with a direct step. */
    private val DEVICE_STEP = Regex(
        "\\b(?:and|then)\\s+(?:then\\s+|also\\s+)?(?:turn|switch|enable|disable|mute|unmute|silence|lock|open|launch|play|start|set)\\b",
        I,
    )

    fun find(sentence: String): Found? {
        val text = sentence.trim()
        val verb = VERB.find(text) ?: return null

        // Exactly one clock time, said once or repeated.
        val cut = mutableListOf<IntRange>()
        val minutes = mutableSetOf<Int>()
        for (re in TIMES) {
            for (m in re.findAll(text)) {
                if (cut.any { it.first <= m.range.last && m.range.first <= it.last }) continue
                val minute = runCatching { ScheduleText.timeOfDay(m.groupValues[1].replace(" ", "")) }.getOrNull() ?: return null
                minutes += minute
                cut += m.range
            }
        }
        if (minutes.size != 1) return null
        val minute = minutes.single()
        val clock = ScheduleText.clock(minute)

        // At most one kind of repeat or day.
        var repeat: Repeat? = null
        var days = ""
        for ((kind, re) in REPEATS) {
            for (m in re.findAll(text)) {
                if (cut.any { it.first <= m.range.last && m.range.first <= it.last }) continue
                if (repeat != null && repeat != kind) return null
                repeat = kind
                if (kind == Repeat.Days) days = m.groupValues[1]
                cut += m.range
            }
        }
        WAKE.findAll(text).forEach { m -> if (cut.none { it.first <= m.range.last && m.range.first <= it.last }) cut += m.range }

        fun without(range: IntRange): String {
            val sb = StringBuilder()
            for (i in range) if (i in text.indices && cut.none { i in it }) sb.append(text[i])
            return sb.toString().replace(Regex("\\s+"), " ")
        }

        // Before the verb: only time, repeat and polite words.
        val lead = without(0 until verb.range.first)
        if (lead.replace(LEAD_FILLER, " ").replace(Regex("[\\s,.;:!?-]+"), "").isNotEmpty()) return null

        // After it: the reminder itself, with no condition, event or phone step.
        val content = without(verb.range.last + 1 until text.length).trim().trim(',', '.', ';', '!', '?', ' ')
            .replace(Regex("\\s+([,.;!?])"), "$1").trim()
        if (CONDITION.containsMatchIn(content) || DEVICE_STEP.containsMatchIn(content)) return null
        val what = content.replace(Regex("^(?:to|that|about|of)\\s+", I), "").trim()
        if (what.length < 2) return null

        val schedule = when (repeat) {
            Repeat.Daily -> "daily $clock"
            Repeat.Weekdays -> "weekdays $clock"
            Repeat.Weekends -> "weekends $clock"
            Repeat.Days -> {
                val list = Regex(DAY, I).findAll(days).map { it.value.lowercase().take(3) }.distinct().joinToString(",")
                "weekly $list $clock"
            }
            Repeat.Today -> "today $clock"
            Repeat.Tomorrow -> "tomorrow $clock"
            null -> "at $clock"
        }
        if (ScheduleText.parseOrNull(schedule) == null) return null

        val lead2 = if (verb.value.equals("tell me", ignoreCase = true)) "Tell me" else "Remind me"
        val prompt = "$lead2 $content"
        val name = what.replaceFirstChar { it.uppercase() }.let { n ->
            if (n.length <= 40) n else n.take(40).substringBeforeLast(' ').ifBlank { n.take(40) }
        }
        return Found(name, schedule, prompt, repeatKnown = repeat != null, clock = clock)
    }

    /** The error for the model, sent before any compile or approval, or null to compile the sentence as before. */
    fun instead(sentence: String): String? = find(sentence)?.let(::message)

    /**
     * The same error when the model's [sentence] lost the reminder but the user's own latest request, the last line
     * of [userWords], is a reminder at a time, and the sentence is at that same time. Asked "Every day at 9am remind
     * me to drink water.", a small model wrote "When I wake up at 9:00 AM, drink water.", which compiled once into a
     * terminal job and once into volume, screen timeout and music steps (phone test e, runs 51817632868 and
     * 51825848935). A sentence at another time, or a request that is not a reminder, compiles as before.
     */
    fun insteadForRequest(userWords: String, sentence: String): String? {
        val request = userWords.lineSequence().map { it.trim() }.lastOrNull { it.isNotEmpty() && !it.startsWith("[") } ?: return null
        val f = find(request) ?: return null
        if (f.clock !in clocks(sentence)) return null
        return message(f)
    }

    /** Every clock time [text] states, as "HH:mm". */
    internal fun clocks(text: String): Set<String> = TIMES.flatMap { re ->
        re.findAll(text).mapNotNull { m ->
            runCatching { ScheduleText.clock(ScheduleText.timeOfDay(m.groupValues[1].replace(" ", ""))) }.getOrNull()
        }.toList()
    }.toSet()

    private fun message(f: Found): String {
        return buildString {
            append("This is a reminder at a time, so it is a scheduled task, not an automation. Nothing was saved and ")
            append("the user was not asked. Call scheduled_task_create now with these arguments: ${f.args}")
            if (!f.repeatKnown) {
                append(" That runs once, at the next ${f.clock}. If the user asked for it every day, use ")
                append("\"schedule\": \"daily ${f.clock}\" instead.")
            }
        }
    }
}
