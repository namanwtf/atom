@file:OptIn(ExperimentalSerializationApi::class)

package atom.automation.rule

import atom.automation.Capability
import atom.automation.schedule.Cron
import atom.automation.schedule.ScheduleText
import atom.core.llm.ToolSpec
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject

data class Issue(val message: String, val fatal: Boolean)

data class ParseResult(val rule: Rule?, val issues: List<Issue>) {
    val errors: List<String> get() = issues.filter { it.fatal }.map { it.message }
    val warnings: List<String> get() = issues.filterNot { it.fatal }.map { it.message }
    val ok: Boolean get() = rule != null && errors.isEmpty()
}

/**
 * Turns model output (or editor JSON) into a valid [Rule]: extracts the JSON, accepts common synonyms and loose
 * value formats, normalises them into the canonical shape, then validates against the live tool catalogue.
 */
object RuleJson {
    val json = Json {
        ignoreUnknownKeys = true
        classDiscriminator = "type"
        explicitNulls = false
        encodeDefaults = true
    }

    private val lenient = Json {
        isLenient = true
        allowTrailingComma = true
        allowComments = true
        ignoreUnknownKeys = true
    }

    fun encode(rule: Rule): String = json.encodeToString(Rule.serializer(), rule)
    fun encodeTrigger(t: Trigger): JsonObject = json.encodeToJsonElement(Trigger.serializer(), t).jsonObject
    fun encodeCondition(c: Condition): JsonObject = json.encodeToJsonElement(Condition.serializer(), c).jsonObject
    fun encodeAction(a: Action): JsonObject = json.encodeToJsonElement(Action.serializer(), a).jsonObject

    private val TRIGGER_ALIASES = mapOf(
        "time" to "schedule", "cron" to "schedule", "interval" to "schedule", "timer" to "schedule", "at_time" to "schedule",
        "charger_plugged" to "charger_connected", "charging_started" to "charger_connected", "power_connected" to "charger_connected",
        "plugged_in" to "charger_connected", "charger_plugged_in" to "charger_connected", "charger" to "charger_connected",
        "charger_unplugged" to "charger_disconnected", "charging_stopped" to "charger_disconnected", "power_disconnected" to "charger_disconnected",
        "unplugged" to "charger_disconnected",
        "battery" to "battery_level", "battery_low" to "battery_level", "battery_below" to "battery_level", "battery_above" to "battery_level",
        "screen_unlocked" to "unlocked", "unlock" to "unlocked", "user_present" to "unlocked", "device_unlocked" to "unlocked",
        "screen_turned_on" to "screen_on", "screen_turned_off" to "screen_off", "screen_locked" to "screen_off",
        "wifi_connect" to "wifi_connected", "wifi_disconnect" to "wifi_disconnected", "connected_to_wifi" to "wifi_connected",
        "bluetooth_connect" to "bluetooth_connected", "bluetooth_disconnect" to "bluetooth_disconnected",
        "headphones_plugged" to "headset_plugged", "headphones_connected" to "headset_plugged", "headset_connected" to "headset_plugged",
        "headphones_unplugged" to "headset_unplugged", "headset_disconnected" to "headset_unplugged",
        "airplane" to "airplane_mode", "airplane_mode_changed" to "airplane_mode", "flight_mode" to "airplane_mode",
        "dnd" to "dnd_changed", "do_not_disturb" to "dnd_changed", "do_not_disturb_changed" to "dnd_changed",
        "geofence" to "location", "location_enter" to "location", "location_leave" to "location", "arrive" to "location", "leave" to "location",
        "notification_received" to "notification", "notification_posted" to "notification",
        "app_launched" to "app_opened", "app_open" to "app_opened", "open_app" to "app_opened",
        "boot" to "boot_completed", "startup" to "boot_completed", "device_boot" to "boot_completed",
    )

    /** Every trigger type a rule can hold, by its JSON name. */
    val TRIGGER_TYPES = setOf(
        "schedule", "charger_connected", "charger_disconnected", "battery_level", "screen_on", "screen_off", "unlocked",
        "wifi_connected", "wifi_disconnected", "bluetooth_connected", "bluetooth_disconnected", "headset_plugged",
        "headset_unplugged", "airplane_mode", "dnd_changed", "location", "notification", "app_opened", "boot_completed",
    )

    /** Fields that only a time trigger has, so a trigger without a type that carries one of them is a time trigger. */
    private val TIME_FIELDS = listOf("schedule", "spec", "cron", "interval_minutes", "minutes", "interval", "time", "at")

    const val UNTYPED_TRIGGER = "The trigger has no type"

    private fun untypedTrigger(t: String) =
        if (t.isEmpty()) "$UNTYPED_TRIGGER: give it one of ${TRIGGER_TYPES.joinToString(", ")}"
        else "$UNTYPED_TRIGGER ATOM knows ('$t'): give it one of ${TRIGGER_TYPES.joinToString(", ")}"

    private val CONDITION_ALIASES = mapOf(
        "time" to "time_window", "time_range" to "time_window", "between" to "time_window", "after" to "time_window", "before" to "time_window",
        "day_of_week" to "days", "weekday" to "days", "weekdays" to "days", "day" to "days",
        "battery_range" to "battery", "battery_level" to "battery",
        "is_charging" to "charging", "charging_state" to "charging", "power" to "charging",
        "wifi" to "wifi_ssid", "ssid" to "wifi_ssid", "connected_wifi" to "wifi_ssid",
        "root" to "rooted", "is_rooted" to "rooted",
    )

    private val ACTION_ALIASES = mapOf(
        "run_agent" to "agent", "prompt" to "agent", "ask_agent" to "agent", "llm" to "agent", "ai" to "agent", "agent_prompt" to "agent",
        "call_tool" to "tool", "tool_call" to "tool", "invoke_tool" to "tool", "device" to "tool",
        "notification" to "notify", "post_notification" to "notify", "notify_user" to "notify", "show_notification" to "notify",
        "delay" to "wait", "sleep" to "wait", "pause" to "wait",
        "stop_if_not" to "stop_unless", "only_if" to "stop_unless", "check" to "stop_unless", "require" to "stop_unless", "stop_if" to "stop_unless",
    )

    fun extractJson(text: String): String? {
        val body = text.replace(Regex("```(?:json)?"), "").trim()
        val start = body.indexOf('{')
        val end = body.lastIndexOf('}')
        return if (start >= 0 && end > start) body.substring(start, end + 1) else null
    }

    fun parse(text: String, tools: List<ToolSpec>? = null, sentence: String = ""): ParseResult {
        val raw = extractJson(text) ?: return ParseResult(null, listOf(Issue("No JSON object found", true)))
        val element = runCatching { lenient.parseToJsonElement(raw) }.getOrElse {
            return ParseResult(null, listOf(Issue("Invalid JSON: ${it.message?.lineSequence()?.firstOrNull()}", true)))
        }
        return parseElement(element, tools, sentence)
    }

    fun parseElement(element: JsonElement, tools: List<ToolSpec>?, sentence: String = ""): ParseResult {
        val issues = mutableListOf<Issue>()
        val root = (element as? JsonObject)?.let { o -> (o["rule"] as? JsonObject) ?: o }
            ?: return ParseResult(null, listOf(Issue("Expected a JSON object", true)))
        val repaired = repairRule(root, sentence, issues)
        val rule = runCatching { json.decodeFromJsonElement(Rule.serializer(), repaired) }.getOrElse {
            // A trigger without a usable type is already reported in plain words; the decoder's message adds nothing.
            if (issues.none { i -> i.message.startsWith(UNTYPED_TRIGGER) }) {
                issues += Issue("Rule shape is wrong: ${it.message?.lineSequence()?.firstOrNull()}", true)
            }
            return ParseResult(null, issues)
        }
        val fixed = dropUnaskedWaits(echoToNotify(fixTools(rule, tools, issues), issues), sentence, issues)
        issues += validate(fixed, tools)
        return ParseResult(fixed, issues.distinct())
    }

    /** Words with which a sentence asks a step to wait for charging or an idle phone. */
    private val ASKS_TO_WAIT = Regex(
        "charg|plug|power|idle|overnight|at night|not using|background|not urgent|no rush|whenever|later",
        RegexOption.IGNORE_CASE,
    )

    /**
     * A compiled rule at a time the user stated runs at that time: a model that adds "wait until charging" to it
     * (small models copy it from the prompt's example) would make a 9:00 reminder arrive whenever the phone is next
     * plugged in. Dropped unless the sentence asks for it. Only for compiled rules ([sentence] given); JSON the user
     * edited keeps what they chose.
     */
    private fun dropUnaskedWaits(rule: Rule, sentence: String, issues: MutableList<Issue>): Rule {
        if (sentence.isBlank() || rule.trigger !is Trigger.Time || ASKS_TO_WAIT.containsMatchIn(sentence)) return rule
        if (rule.actions.none { it is Action.Agent && it.waitFor != WaitFor.None }) return rule
        issues += Issue("Runs at the stated time; removed a wait for charging or idle the sentence did not ask for", false)
        return rule.copy(actions = rule.actions.map { if (it is Action.Agent) it.copy(waitFor = WaitFor.None) else it })
    }

    /** Tools that run a command line: a step on one of these that only prints text is a message for the user. */
    private val COMMAND_TOOLS = setOf("terminal_run", "terminal_job_start", "terminal_session", "shell")

    /** Shell characters that make a command line more than a plain echo (chaining, pipes, redirects, expansions). */
    private val SHELL_SPECIAL = Regex("[;&|<>`$(){}*?%\\[\\]\\\\]")

    /**
     * The text of a command line that does nothing but print it (`echo 'Drink water'`, `printf "Stand up\\n"`), or
     * null for anything else. Escapes and quoting beyond one plain pair are left alone: such a command is not "just
     * printing a message".
     */
    fun echoedText(command: String): String? {
        val m = Regex("^\\s*(echo|printf)((?:\\s+-[neE]+)*)\\s+(.+?)\\s*$", RegexOption.DOT_MATCHES_ALL).find(command) ?: return null
        var rest = m.groupValues[3]
        val q = rest.first()
        if ((q == '\'' || q == '"') && rest.length >= 2 && rest.last() == q) {
            rest = rest.substring(1, rest.length - 1)
            if (q in rest) return null
        } else if ('\'' in rest || '"' in rest) {
            return null
        }
        if (m.groupValues[1] == "printf") rest = rest.removeSuffix("\\n")
        if (SHELL_SPECIAL.containsMatchIn(rest)) return null
        return rest.trim().takeIf { it.isNotEmpty() && '\n' !in it }
    }

    /**
     * A step that runs a terminal command only to print a line (small models write a reminder as `echo 'Drink water'`)
     * shows nobody anything: the output lands in a background job. It becomes the notification it was meant to be,
     * so the user sees it, it needs no terminal, and a timed one is then recognised as a reminder.
     */
    private fun echoToNotify(rule: Rule, issues: MutableList<Issue>): Rule {
        var changed = false
        val actions = rule.actions.map { a ->
            val command = (a as? Action.Tool)?.takeIf { it.tool in COMMAND_TOOLS }?.let { str(it.args["command"]) }
            val text = command?.let(::echoedText) ?: return@map a
            changed = true
            Action.Notify("ATOM", text)
        }
        if (!changed) return rule
        issues += Issue("A message for the user is a notification, not a terminal command; changed the echo step to a notification", false)
        return rule.copy(actions = actions)
    }

    // ------------------------------------------------------------------ repair

    private fun repairRule(o: JsonObject, sentence: String, issues: MutableList<Issue>): JsonObject {
        val m = o.toMutableMap()
        val name = str(m["name"]) ?: str(m["title"])
        m["name"] = JsonPrimitive(name?.takeIf { it.isNotBlank() } ?: sentence.take(48).ifBlank { "Automation" })
        m.remove("title")
        if (m["sentence"] == null && sentence.isNotBlank()) m["sentence"] = JsonPrimitive(sentence)
        val trig = m["trigger"] ?: m["when"] ?: m["event"]
        m.remove("when"); m.remove("event")
        when {
            trig == null -> issues += Issue("The rule has no trigger", true)
            else -> {
                val one = if (trig is JsonArray) {
                    if (trig.size > 1) issues += Issue("Only one trigger per rule; kept the first", false)
                    trig.firstOrNull()
                } else trig
                if (one != null) m["trigger"] = repairTrigger(asTyped(one), issues)
            }
        }
        m["conditions"] = JsonArray(list(m["conditions"] ?: m["if"] ?: m["only_if"]).map { repairCondition(asTyped(it), issues) })
        m.remove("if"); m.remove("only_if")
        val actions = list(m["actions"] ?: m["then"] ?: m["do"] ?: m["steps"])
        m.remove("then"); m.remove("do"); m.remove("steps")
        m["actions"] = JsonArray(actions.map { repairAction(asTyped(it), issues) })
        val once = m["once"]
        val onceValue = (once as? JsonPrimitive)?.content?.trim()?.lowercase()
        when (onceValue) {
            "true", "yes", "1" -> m["once"] = JsonPrimitive(true)
            "false", "no", "0" -> m["once"] = JsonPrimitive(false)
            else -> m.remove("once")
        }
        val stepCaps = m["step_capabilities"]
        if (stepCaps is JsonArray) {
            m["step_capabilities"] = JsonArray(stepCaps.mapNotNull { str(it)?.let(Capability::fromTag)?.tag?.let(::JsonPrimitive) })
        } else {
            m.remove("step_capabilities")
        }
        return JsonObject(m)
    }

    private fun list(e: JsonElement?): List<JsonElement> = when (e) {
        null, JsonNull -> emptyList()
        is JsonArray -> e
        else -> listOf(e)
    }

    private fun asTyped(e: JsonElement): JsonObject = when (e) {
        is JsonObject -> e
        is JsonPrimitive -> JsonObject(mapOf("type" to e))
        else -> JsonObject(emptyMap())
    }

    private fun key(s: String) = s.trim().lowercase().replace(Regex("[\\s\\-.]+"), "_")

    private fun type(o: MutableMap<String, JsonElement>, aliases: Map<String, String>): String {
        val raw = str(o["type"]) ?: str(o["kind"]) ?: str(o["action"]) ?: str(o["trigger"]) ?: ""
        o.remove("kind")
        val k = key(raw)
        val t = aliases[k] ?: k
        o["type"] = JsonPrimitive(t)
        return t
    }

    private fun rename(o: MutableMap<String, JsonElement>, target: String, vararg sources: String) {
        if (o[target] != null && o[target] != JsonNull) return
        for (s in sources) {
            val v = o.remove(s) ?: continue
            if (v != JsonNull) {
                o[target] = v
                return
            }
        }
    }

    private fun repairTrigger(src: JsonObject, issues: MutableList<Issue>): JsonObject {
        val o = src.toMutableMap()
        val typeText = str(o["type"]) ?: str(o["kind"])
        val rawType = key(typeText ?: "")
        var t = type(o, TRIGGER_ALIASES)
        if (t !in TRIGGER_TYPES) {
            // No type, or one that is not a trigger: a time in the object (or a time given as the type, "09:00") is a
            // time trigger; anything else is reported plainly rather than as a serializer error.
            val timeAsType = typeText?.takeIf { it.isNotBlank() }?.let { normaliseSchedule(it) }
            if (timeAsType != null && TIME_FIELDS.none { o[it] != null && o[it] != JsonNull }) o["schedule"] = JsonPrimitive(timeAsType)
            val inferred = if (TIME_FIELDS.any { o[it] != null && o[it] != JsonNull }) "schedule" else null
            if (inferred == null) {
                issues += Issue(untypedTrigger(t), true)
                return JsonObject(o)
            }
            if (t.isNotEmpty() && timeAsType == null) issues += Issue("Trigger type '$t' read as a time trigger", false)
            t = inferred
            o["type"] = JsonPrimitive(t)
        }
        when (t) {
            "schedule" -> {
                val schedule = str(o["schedule"]) ?: str(o["spec"])
                    ?: str(o["cron"])?.let { "cron $it" }
                    ?: (str(o["interval_minutes"]) ?: str(o["minutes"]))?.let { "every ${it}m" }
                    ?: str(o["interval"])?.let { "every $it" }
                    ?: str(o["time"])?.let { t -> str(o["days"])?.let { "weekly $it $t" } ?: "daily $t" }
                    ?: (o["days"] as? JsonArray)?.let { d -> str(o["at"])?.let { "weekly ${d.joinToString(",") { str(it) ?: "" }} $it" } }
                    ?: str(o["at"])?.let { "daily $it" }
                val normalised = schedule?.let { s -> normaliseSchedule(s) }
                if (normalised == null) issues += Issue("Time trigger needs a valid schedule (got '${schedule ?: ""}')", true)
                listOf("spec", "cron", "interval_minutes", "minutes", "interval", "time", "days", "at").forEach { o.remove(it) }
                o["schedule"] = JsonPrimitive(normalised ?: schedule ?: "")
            }
            "battery_level" -> {
                if (o["direction"] == null) {
                    when {
                        o["below"] != null -> { o["percent"] = o.remove("below")!!; o["direction"] = JsonPrimitive("below") }
                        o["above"] != null -> { o["percent"] = o.remove("above")!!; o["direction"] = JsonPrimitive("above") }
                        rawType.endsWith("above") -> o["direction"] = JsonPrimitive("above")
                        else -> o["direction"] = JsonPrimitive("below")
                    }
                }
                rename(o, "percent", "level", "threshold", "value")
                o["direction"] = JsonPrimitive(if (str(o["direction"])?.lowercase()?.startsWith("a") == true || str(o["direction"]) == ">" ) "above" else "below")
                o["percent"] = JsonPrimitive((percent(o["percent"]) ?: 20).coerceIn(1, 100))
            }
            "wifi_connected", "wifi_disconnected" -> { rename(o, "ssid", "network", "name", "wifi"); blankToNull(o, "ssid") }
            "bluetooth_connected", "bluetooth_disconnected" -> { rename(o, "device", "name", "address", "device_name", "mac"); blankToNull(o, "device") }
            "airplane_mode", "dnd_changed" -> {
                rename(o, "on", "enabled", "state", "value")
                o["on"]?.let { v -> o["on"] = bool(v)?.let(::JsonPrimitive) ?: JsonNull }
            }
            "location" -> {
                rename(o, "latitude", "lat")
                rename(o, "longitude", "lng", "lon", "long")
                rename(o, "radius_m", "radius", "radius_meters", "meters")
                if (o["transition"] == null) o["transition"] = JsonPrimitive(if (rawType == "leave" || rawType == "location_leave") "leave" else "enter")
                o["transition"] = JsonPrimitive(if (str(o["transition"])?.lowercase()?.let { it.startsWith("l") || it.startsWith("ex") } == true) "leave" else "enter")
                rename(o, "label", "place", "name")
                o["radius_m"] = JsonPrimitive((num(o["radius_m"])?.toInt() ?: 200).coerceIn(50, 50_000))
            }
            "notification" -> {
                rename(o, "app", "package", "app_name", "package_name", "from")
                rename(o, "contains", "text", "keyword", "matches", "match", "filter")
                blankToNull(o, "app"); blankToNull(o, "contains")
            }
            "app_opened" -> rename(o, "app", "package", "app_name", "package_name", "name")
        }
        return JsonObject(o)
    }

    private fun repairCondition(src: JsonObject, issues: MutableList<Issue>): JsonObject {
        val o = src.toMutableMap()
        val rawType = key(str(o["type"]) ?: "")
        when (type(o, CONDITION_ALIASES)) {
            "time_window" -> {
                rename(o, "start", "from", "after", "begin")
                rename(o, "end", "to", "until", "before")
                if (rawType == "after" && o["end"] == null) o["end"] = JsonPrimitive("23:59")
                if (rawType == "before" && o["start"] == null) o["start"] = JsonPrimitive("00:00")
                for (k in listOf("start", "end")) {
                    val t = str(o[k])?.let { runCatching { ScheduleText.clock(ScheduleText.timeOfDay(it)) }.getOrNull() }
                    if (t == null) issues += Issue("Time window needs valid start and end times", true)
                    o[k] = JsonPrimitive(t ?: "00:00")
                }
            }
            "days" -> {
                rename(o, "days", "value", "on")
                val tokens = when (val d = o["days"]) {
                    is JsonArray -> d.mapNotNull { str(it) }.joinToString(",")
                    else -> str(d) ?: rawType.takeIf { it == "weekdays" } ?: ""
                }
                val days = runCatching { ScheduleText.days(tokens) }.getOrNull()
                if (days == null) issues += Issue("Day condition needs day names", true)
                o["days"] = JsonArray(java.time.DayOfWeek.entries.filter { days?.contains(it) == true }.map { JsonPrimitive(ScheduleText.dayShort(it).lowercase()) })
            }
            "battery" -> {
                rename(o, "min", "above", "at_least", "from")
                rename(o, "max", "below", "at_most", "to")
                percent(o["min"])?.let { o["min"] = JsonPrimitive(it.coerceIn(0, 100)) } ?: o.remove("min")
                percent(o["max"])?.let { o["max"] = JsonPrimitive(it.coerceIn(0, 100)) } ?: o.remove("max")
            }
            "charging" -> { rename(o, "charging", "value", "state", "is_charging"); o["charging"] = JsonPrimitive(o["charging"]?.let(::bool) ?: true) }
            "wifi_ssid" -> { rename(o, "ssid", "network", "name"); o["connected"] = JsonPrimitive(o["connected"]?.let(::bool) ?: true) }
            "rooted" -> { rename(o, "rooted", "value"); o["rooted"] = JsonPrimitive(o["rooted"]?.let(::bool) ?: true) }
            else -> issues += Issue("Unknown condition '${str(o["type"])}'", true)
        }
        return JsonObject(o)
    }

    private fun repairAction(src: JsonObject, issues: MutableList<Issue>): JsonObject {
        val o = src.toMutableMap()
        if (o["type"] == null && (o["tool"] != null || o["tool_name"] != null)) o["type"] = JsonPrimitive("tool")
        if (o["type"] == null && o["prompt"] != null) o["type"] = JsonPrimitive("agent")
        when (type(o, ACTION_ALIASES)) {
            "agent" -> {
                rename(o, "prompt", "text", "instruction", "instructions", "task", "message", "query")
                rename(o, "wait_for", "waitFor", "wait_until", "run_when", "defer_until")
                val w = str(o["wait_for"])?.lowercase().orEmpty()
                o["wait_for"] = JsonPrimitive(when { "charg" in w -> "charging"; "idle" in w -> "idle"; else -> "none" })
                val caps = o["capabilities"]
                if (caps is JsonArray) o["capabilities"] = JsonArray(caps.mapNotNull { str(it)?.let(Capability::fromTag)?.tag?.let(::JsonPrimitive) })
                else o.remove("capabilities")
            }
            "tool" -> {
                rename(o, "tool", "name", "tool_name", "function")
                rename(o, "args", "arguments", "params", "parameters", "input")
                o["args"] = when (val a = o["args"]) {
                    is JsonObject -> a
                    is JsonPrimitive -> runCatching { lenient.parseToJsonElement(a.content).jsonObject }.getOrElse { JsonObject(emptyMap()) }
                    else -> JsonObject(emptyMap())
                }
            }
            "notify" -> {
                rename(o, "title", "heading", "subject")
                rename(o, "text", "message", "body", "content")
                if (o["title"] == null) o["title"] = JsonPrimitive("ATOM")
            }
            "wait" -> {
                rename(o, "seconds", "duration", "secs", "time", "delay", "value")
                val s = o["seconds"]?.let { v -> num(v)?.toInt() ?: str(v)?.let(::seconds) }
                if (s == null) issues += Issue("Wait needs a number of seconds", true)
                o["seconds"] = JsonPrimitive((s ?: 1).coerceIn(1, MAX_WAIT_SECONDS))
            }
            "stop_unless" -> {
                val c = o["condition"] ?: o["if"] ?: JsonObject(o.filterKeys { it != "type" })
                o.keys.retainAll(setOf("type"))
                o["condition"] = repairCondition(asTyped(c), issues)
            }
            else -> issues += Issue("Unknown action '${str(o["type"])}'", true)
        }
        return JsonObject(o)
    }

    private fun blankToNull(o: MutableMap<String, JsonElement>, k: String) {
        val s = str(o[k])
        if (s == null || s.isBlank() || s == "any" || s == "*") o.remove(k)
    }

    fun normaliseSchedule(text: String): String? {
        val s = ScheduleText.parseOrNull(text) ?: ScheduleText.parseOrNull("daily $text")
            ?: Cron.parseOrNull(text)?.let { atom.automation.schedule.Schedule.CronSchedule(it.expression) }
        return s?.let { ScheduleText.encode(it) }
    }

    private fun str(e: JsonElement?): String? = (e as? JsonPrimitive)?.takeIf { it !is JsonNull }?.content
    private fun num(e: JsonElement?): Double? = (e as? JsonPrimitive)?.let { it.doubleOrNull ?: it.content.trim().toDoubleOrNull() }
    private fun bool(e: JsonElement): Boolean? = (e as? JsonPrimitive)?.let {
        it.booleanOrNull ?: when (it.content.trim().lowercase()) {
            "on", "yes", "enabled", "true", "1" -> true
            "off", "no", "disabled", "false", "0" -> false
            else -> null
        }
    }
    private fun percent(e: JsonElement?): Int? = (e as? JsonPrimitive)?.let { it.intOrNull ?: it.content.trim().removeSuffix("%").trim().toDoubleOrNull()?.toInt() }
    private fun seconds(text: String): Int? {
        val t = text.trim().lowercase()
        Regex("^(\\d+)\\s*(s|sec|secs|second|seconds)?$").find(t)?.let { return it.groupValues[1].toInt() }
        return runCatching { ScheduleText.durationMinutes(t) * 60 }.getOrNull()
    }

    // ------------------------------------------------------------------ tools

    /** Maps near-miss tool names onto real ones; anything unrecognisable becomes an agent step. */
    private fun fixTools(rule: Rule, tools: List<ToolSpec>?, issues: MutableList<Issue>): Rule {
        if (tools.isNullOrEmpty()) return rule
        val names = tools.map { it.name }.toSet()
        val actions = rule.actions.map { a ->
            if (a !is Action.Tool || a.tool in names) return@map a
            val guess = closestTool(a.tool, names)
            if (guess != null) {
                issues += Issue("Tool '${a.tool}' does not exist; using '$guess'", false)
                a.copy(tool = guess)
            } else {
                issues += Issue("No tool named '${a.tool}'; it will be done by the agent instead", false)
                Action.Agent("Use your tools to do this: ${a.tool.replace('_', ' ')} with ${a.args}", capabilities = setOf(Capability.DeviceControl, Capability.DeviceRead))
            }
        }
        return rule.copy(actions = actions)
    }

    fun closestTool(name: String, names: Set<String>): String? {
        val n = key(name)
        names.firstOrNull { it.equals(n, true) }?.let { return it }
        names.firstOrNull { it.contains(n) || n.contains(it) }?.let { return it }
        val best = names.minByOrNull { distance(n, it) } ?: return null
        return best.takeIf { distance(n, it) <= maxOf(2, n.length / 4) }
    }

    private fun distance(a: String, b: String): Int {
        val dp = IntArray(b.length + 1) { it }
        for (i in 1..a.length) {
            var prev = dp[0]
            dp[0] = i
            for (j in 1..b.length) {
                val tmp = dp[j]
                dp[j] = minOf(dp[j] + 1, dp[j - 1] + 1, prev + if (a[i - 1] == b[j - 1]) 0 else 1)
                prev = tmp
            }
        }
        return dp[b.length]
    }

    // ------------------------------------------------------------------ validation

    fun validate(rule: Rule, tools: List<ToolSpec>?): List<Issue> {
        val out = mutableListOf<Issue>()
        if (rule.name.isBlank()) out += Issue("Give the automation a name", true)
        if (rule.actions.isEmpty()) out += Issue("Add at least one action", true)
        when (val t = rule.trigger) {
            is Trigger.Time -> if (ScheduleText.parseOrNull(t.schedule) == null) out += Issue("Invalid schedule '${t.schedule}'", true)
            is Trigger.Location -> {
                if (t.latitude !in -90.0..90.0 || t.longitude !in -180.0..180.0) out += Issue("Location coordinates are out of range", true)
                if (t.latitude == 0.0 && t.longitude == 0.0) out += Issue("Set the place on the location trigger", true)
            }
            is Trigger.AppOpened -> if (t.app.isBlank()) out += Issue("Pick which app opening triggers this", true)
            is Trigger.BatteryLevel -> if (t.percent !in 1..100) out += Issue("Battery level must be 1-100%", true)
            else -> Unit
        }
        rule.actions.forEachIndexed { i, a ->
            val n = i + 1
            when (a) {
                is Action.Agent -> if (a.prompt.isBlank()) out += Issue("Step $n: the agent needs a prompt", true)
                is Action.Notify -> if (a.title.isBlank() && a.text.isBlank()) out += Issue("Step $n: the notification is empty", true)
                is Action.Wait -> if (a.seconds !in 1..MAX_WAIT_SECONDS) out += Issue("Step $n: wait 1-$MAX_WAIT_SECONDS seconds", true)
                is Action.Tool -> {
                    val spec = tools?.firstOrNull { it.name == a.tool }
                    if (a.tool.isBlank()) out += Issue("Step $n: pick a tool", true)
                    else if (tools != null && tools.isNotEmpty() && spec == null) out += Issue("Step $n: unknown tool '${a.tool}'", true)
                    spec?.let { s ->
                        val required = (s.parameters["required"] as? JsonArray)?.mapNotNull { str(it) }.orEmpty()
                        val missing = required.filter { it !in a.args }
                        if (missing.isNotEmpty()) out += Issue("Step $n: ${a.tool} needs ${missing.joinToString()}", true)
                    }
                }
                is Action.StopUnless -> Unit
            }
        }
        return out
    }
}
