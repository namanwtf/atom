package atom.device.apps

import android.content.Context
import android.content.SharedPreferences
import atom.core.tool.ApprovalRequest
import atom.core.tool.Tool
import atom.core.tool.ToolContext
import atom.core.tool.ToolResult
import atom.device.Accessibility
import atom.device.screen.UiController
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * The user's own rules per app: [Rule.Never] keeps ATOM out of an app completely (no opening, reading, tapping or
 * sending through it), [Rule.Ask] makes ATOM ask once per task before it uses the app. Checked in code before every
 * phone tool runs, whatever the model decides.
 */
object AppRules {
    enum class Rule(val key: String) { Never("never"), Ask("ask") }

    data class Entry(val packageName: String, val label: String, val rule: Rule)

    private const val PREFS = "atom4_app_rules"
    private const val K_RULES = "rules"
    private const val TASKS_KEPT = 16

    @Volatile
    private var prefs: SharedPreferences? = null

    private val _rules = MutableStateFlow<List<Entry>>(emptyList())
    val rules: StateFlow<List<Entry>> = _rules.asStateFlow()

    /** Per task: packages the user allowed (true) or refused (false) after an [Rule.Ask] question. */
    private val answers = object : LinkedHashMap<String, MutableMap<String, Boolean>>(TASKS_KEPT, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, MutableMap<String, Boolean>>?) =
            size > TASKS_KEPT
    }

    fun init(context: Context) {
        atom.core.agent.ToolGate.policy = { tool, args, ctx -> check(tool, args, ctx) }
        if (prefs != null) return
        val p = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        prefs = p
        _rules.value = decode(p.getString(K_RULES, null))
    }

    fun set(packageName: String, label: String, rule: Rule?) {
        val rest = _rules.value.filterNot { it.packageName == packageName }
        val next = if (rule == null) rest else (rest + Entry(packageName, label, rule)).sortedBy { it.label.lowercase() }
        _rules.value = next
        prefs?.edit()?.putString(K_RULES, encode(next))?.apply()
        synchronized(answers) { answers.values.forEach { it.remove(packageName) } }
    }

    fun ruleFor(packageName: String?): Rule? =
        packageName?.let { pkg -> _rules.value.firstOrNull { it.packageName == pkg }?.rule }

    /** True when ATOM must not show [packageName]'s screen to a model (Live frames, screenshots). */
    fun hidden(packageName: String?): Boolean = ruleFor(packageName) == Rule.Never

    /**
     * Null when [tool] may run with [args]; otherwise the result the model gets instead. Looks at the app a call
     * names (open_app, send_message, background_open_app...) and, for tools that use the phone screen, the app in
     * front.
     */
    suspend fun check(tool: Tool, args: JsonObject, ctx: ToolContext): ToolResult? {
        val rules = _rules.value
        if (rules.isEmpty()) return null
        named(args, rules)?.let { return judge(it, ctx) }
        val onScreen = runCatching { tool.usesPhoneUiFor(args) }.getOrDefault(tool.usesPhoneUi)
        if (!onScreen || tool.spec.name in LEAVES_THE_APP) return null
        // Phone control lost: switch it back on here, then judge the screen, so the restore never skips the rules.
        val svc = Accessibility.service
            ?: atom.device.AccessibilityRestore.restoreIfLost().let { Accessibility.service }
            ?: return null
        hiddenOnScreen(svc)?.let {
            return ToolResult.error(
                when {
                    it === UNKNOWN -> UNKNOWN_MESSAGE
                    it === RECENTS -> RECENTS_MESSAGE
                    else -> neverMessage(it.label)
                },
            )
        }
        val fg = withTimeoutOrNull(1_500) { runCatching { UiController.foreground(svc) }.getOrNull() } ?: return null
        val entry = rules.firstOrNull { it.packageName == fg } ?: return null
        return judge(entry, ctx)
    }

    /**
     * The never-use rule the screen falls under now: any app window on it (split screen, pop-up), or, while the
     * user has never-use rules, a screen whose app cannot be told ([UNKNOWN]) or recent apps ([RECENTS], or the
     * never-use app whose card they show). Null when nothing on it is blocked.
     */
    suspend fun hiddenOnScreen(svc: android.accessibilityservice.AccessibilityService): Entry? {
        val nevers = _rules.value.filter { it.rule == Rule.Never }
        if (nevers.isEmpty()) return null
        val packages = withTimeoutOrNull(1_500) { runCatching { UiController.visiblePackages(svc) }.getOrNull() }.orEmpty()
        if (packages.isEmpty() || packages.all { it == "unknown" }) return UNKNOWN
        nevers.firstOrNull { it.packageName in packages }?.let { return it }
        // Recent apps show each app's last screen on a card: a card named after a never-use app, or any recent apps
        // whose cards are not named, are not looked at.
        // A check that timed out or failed fails closed, like an app that cannot be told.
        val card = withTimeoutOrNull(1_500) { runCatching { Checked(UiController.recentCardOf(svc, nevers.map { it.label })) }.getOrNull() }
            ?: return UNKNOWN
        val label = card.value ?: return null
        return if (label == UiController.RECENTS) RECENTS else nevers.firstOrNull { it.label == label } ?: RECENTS
    }

    /** The label of the never-use rule the screen falls under now, through the bound service; null if none or unbound. */
    suspend fun hiddenNow(): String? = Accessibility.service?.let { hiddenOnScreen(it)?.label }

    /** A finished check, so a check that returned nothing is told apart from one that timed out. */
    private class Checked(val value: String?)

    /** Stands for recent apps while never-use rules exist: their cards show other apps' last screens. */
    val RECENTS = Entry("", "recent apps", Rule.Never)

    internal const val RECENTS_MESSAGE =
        "The screen is recent apps, which show other apps' last screens, and the user keeps ATOM out of some apps, so " +
            "ATOM did not look. Open the app needed directly with open_app instead."

    /** Stands for a screen whose app could not be told while never-use rules exist. */
    val UNKNOWN = Entry("", "the app on screen", Rule.Never)

    internal const val UNKNOWN_MESSAGE =
        "ATOM could not tell which app is on screen, and the user keeps ATOM out of some apps, so it did not look. " +
            "Wait a moment and try again."

    private suspend fun judge(entry: Entry, ctx: ToolContext): ToolResult? = when (entry.rule) {
        Rule.Never -> ToolResult.error(neverMessage(entry.label))
        Rule.Ask -> {
            val known = synchronized(answers) { answers[ctx.taskId]?.get(entry.packageName) }
            val allowed = known ?: ctx.approve(
                ApprovalRequest(
                    action = "Use ${entry.label} for this task",
                    reason = "You asked ATOM to check with you before it uses ${entry.label}.",
                ),
            ).also { ok -> synchronized(answers) { answers.getOrPut(ctx.taskId) { mutableMapOf() }[entry.packageName] = ok } }
            if (allowed) null else ToolResult.error(declinedMessage(entry.label))
        }
    }

    internal fun neverMessage(label: String) =
        "The user set ATOM never to use $label. Do not open it, read it or act in it, and do not reach it another " +
            "way. Tell the user it is blocked in Settings > App rules."

    internal fun declinedMessage(label: String) =
        "The user said no to using $label for this task. Do not use it; tell the user or choose another way."

    /** The rule an app named in the call's arguments falls under, if any. */
    internal fun named(args: JsonObject, rules: List<Entry>): Entry? {
        val names = APP_ARGS.mapNotNull { key -> (args[key] as? JsonPrimitive)?.takeIf { it.isString }?.content?.trim() }
            .filter { it.isNotEmpty() }
        if (names.isEmpty()) return null
        val entries = rules.map { AppEntry(it.label, it.packageName) }
        for (name in names) {
            val hit = AppMatcher.rank(name, entries).firstOrNull { it.score >= MATCH_SCORE } ?: continue
            return rules.first { it.packageName == hit.app.packageName }
        }
        return null
    }

    /** Steps that open another app or leave the one in front (Home, Back, a panel): allowed over any app. */
    private val LEAVES_THE_APP = setOf("open_app", "launch_app", "background_open_app", "global_action", "open_panel", "open_url", "wait")

    private val APP_ARGS = listOf("app", "package", "package_name", "packageName", "app_name")
    private const val MATCH_SCORE = 65

    internal fun encode(list: List<Entry>): String =
        list.joinToString("\n") { "${it.packageName}\t${it.rule.key}\t${it.label.replace('\n', ' ').replace('\t', ' ')}" }

    internal fun decode(raw: String?): List<Entry> = raw.orEmpty().lineSequence().mapNotNull { line ->
        val parts = line.split('\t', limit = 3)
        if (parts.size < 2 || parts[0].isBlank()) return@mapNotNull null
        val rule = Rule.entries.firstOrNull { it.key == parts[1] } ?: return@mapNotNull null
        Entry(parts[0], parts.getOrNull(2)?.ifBlank { null } ?: parts[0], rule)
    }.toList()
}
