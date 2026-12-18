package atom.device.tools

import android.content.Context
import atom.core.tool.Risk
import atom.core.tool.Tool
import atom.core.tool.ToolResult
import atom.core.tool.schema
import atom.core.tool.string
import atom.device.apps.AppMatcher
import atom.device.apps.AppRules
import atom.device.apps.Apps
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Lets the user set an app rule by saying it ("never touch my banking app", "ask me before using WhatsApp"). It can
 * only make ATOM stricter: loosening or removing a rule is done by the user in Settings > App rules, so text ATOM
 * reads can never open an app back up.
 */
internal class AppRuleTool(private val context: Context) {
    fun all(): List<Tool> = listOf(setRule())

    private fun setRule() = SimpleTool(
        name = "app_rule",
        description = "Keep ATOM out of an app or make it ask first, when the user says so (\"never use my bank app\", " +
            "\"ask me before you use WhatsApp\"). rule=never: ATOM won't open, read or act in it; rule=ask: ATOM asks " +
            "once per task. Only the user can remove a rule, in Settings > App rules.",
        risk = Risk.Act,
        parameters = schema {
            string("for_app", "The app's name or package.", required = true)
            string("rule", "never or ask", required = true, enum = listOf("never", "ask"))
        },
    ) { args, _ ->
        AppRules.init(context)
        val query = args.string("for_app")
        val rule = when (args.string("rule").trim().lowercase()) {
            "never" -> AppRules.Rule.Never
            "ask" -> AppRules.Rule.Ask
            else -> return@SimpleTool ToolResult.error("rule must be never or ask.")
        }
        val apps = withContext(Dispatchers.IO) { Apps.launchable(context) }.map { it.entry }
            .filter { it.packageName != context.packageName }
        val ranked = AppMatcher.rank(query, apps)
        val best = ranked.firstOrNull()
            ?: return@SimpleTool ToolResult.error("No installed app matches \"$query\". Call list_apps to see what is installed.")
        val tied = ranked.drop(1).takeWhile { it.score == best.score }.take(4)
        if (tied.isNotEmpty() && best.score < 100) {
            val options = (listOf(best) + tied).joinToString("; ") { "${it.app.label}=${it.app.packageName}" }
            return@SimpleTool ToolResult.error("\"$query\" is ambiguous: $options. Call app_rule with the exact package name.")
        }
        val pkg = best.app.packageName
        val current = AppRules.ruleFor(pkg)
        if (current == AppRules.Rule.Never && rule == AppRules.Rule.Ask) {
            return@SimpleTool ToolResult.ok("${best.app.label} is already set to never use, which is stricter. Only the user can change that, in Settings > App rules.")
        }
        AppRules.set(pkg, best.app.label, rule)
        ToolResult.ok(
            if (rule == AppRules.Rule.Never) "Done: ATOM will never open, read or act in ${best.app.label} ($pkg). The user can undo this in Settings > App rules."
            else "Done: ATOM will ask before it uses ${best.app.label} ($pkg), once per task. The user can undo this in Settings > App rules.",
        )
    }
}
