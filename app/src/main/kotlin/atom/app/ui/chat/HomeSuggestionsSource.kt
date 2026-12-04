package atom.app.ui.chat

import android.app.AppOpsManager
import android.app.usage.UsageStats
import android.app.usage.UsageStatsManager
import android.content.Context
import android.content.Intent
import android.os.Process
import atom.app.R
import atom.app.data.ConversationSummary
import java.util.Calendar
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** The chips for the empty home, and whether usage access is on (so the screen can offer to enable it). */
internal data class HomeState(val suggestions: List<HomeSuggestion>, val usageAccessGranted: Boolean)

/** Reads the real signals off the main thread and hands them to [HomeSuggestions]. */
internal object HomeSuggestionsSource {
    private const val WINDOW_MS = 7 * 24 * 3_600_000L
    private const val RANK_LIMIT = 12
    private const val RECENT_LIMIT = 4

    suspend fun load(context: Context, summaries: List<ConversationSummary>): HomeState = withContext(Dispatchers.IO) {
        val app = context.applicationContext
        val granted = usageGranted(app)
        val installed = runCatching { installed(app) }.getOrDefault(emptyList())
        val ranked = if (granted) runCatching { usageRanked(app, installed) }.getOrDefault(emptyList()) else emptyList()
        val recents = summaries.asSequence()
            .filter { it.title.isNotBlank() }
            .sortedByDescending { it.updatedAt }
            .map { it.title }
            .take(RECENT_LIMIT)
            .toList()
        val hour = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
        HomeState(
            HomeSuggestions.build(HomeSignals(installed, ranked, recents, hour, granted), ResourceCopy(app)),
            granted,
        )
    }

    /** Apps with a launcher icon, via the launcher `<queries>` entry; never ATOM itself. */
    private fun installed(context: Context): List<InstalledApp> {
        val pm = context.packageManager
        val launcher = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        return pm.queryIntentActivities(launcher, 0)
            .filter { it.activityInfo.packageName != context.packageName }
            .map { InstalledApp(it.activityInfo.packageName, it.loadLabel(pm).toString().trim()) }
            .distinctBy { it.packageName }
    }

    /** Most foreground time over the last week first; the launcher is left out, it is not something to "open". */
    private fun usageRanked(context: Context, installed: List<InstalledApp>): List<String> {
        val usm = context.getSystemService(UsageStatsManager::class.java) ?: return emptyList()
        val end = System.currentTimeMillis()
        val stats = usm.queryAndAggregateUsageStats(end - WINDOW_MS, end).values
        val homes = context.packageManager
            .queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME), 0)
            .map { it.activityInfo.packageName }
            .toSet()
        val known = installed.map { it.packageName }.toSet()
        return stats.asSequence()
            .filter { it.totalTimeInForeground > 0 && it.packageName in known && it.packageName !in homes }
            .sortedWith(compareByDescending<UsageStats> { it.totalTimeInForeground }.thenByDescending { it.lastTimeUsed })
            .map { it.packageName }
            .take(RANK_LIMIT)
            .toList()
    }

    /** The same check the usage tool makes: the app-ops entry that the system settings screen flips. */
    @Suppress("DEPRECATION")
    fun usageGranted(context: Context): Boolean {
        val ops = context.getSystemService(AppOpsManager::class.java) ?: return false
        return runCatching {
            ops.unsafeCheckOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), context.packageName) == AppOpsManager.MODE_ALLOWED
        }.getOrDefault(false)
    }

    private class ResourceCopy(private val c: Context) : HomeCopy {
        private fun s(id: Int, vararg a: Any) = c.getString(id, *a)
        override fun openTitle(app: String) = s(R.string.home_suggest_open, app)
        override fun openPrompt(app: String) = s(R.string.home_suggest_open_prompt, app)
        override fun catchUpTitle(app: String) = s(R.string.home_suggest_catch_up, app)
        override fun catchUpPrompt(app: String) = s(R.string.home_suggest_catch_up_prompt, app)
        override fun continueTitle(topic: String) = s(R.string.home_suggest_continue, topic)
        override fun continuePrompt(topic: String) = s(R.string.home_suggest_continue_prompt, topic)
        override fun morningTitle() = s(R.string.home_suggest_morning)
        override fun morningPrompt() = s(R.string.home_suggest_morning_prompt)
        override fun eveningTitle() = s(R.string.home_suggest_evening)
        override fun eveningPrompt() = s(R.string.home_suggest_evening_prompt)
        override fun screenTitle() = s(R.string.chat_suggest_screen)
        override fun screenPrompt() = s(R.string.chat_suggest_screen_prompt)
        override fun storageTitle() = s(R.string.home_suggest_storage)
        override fun storagePrompt() = s(R.string.home_suggest_storage_prompt)
        override fun webTitle() = s(R.string.chat_suggest_web)
        override fun webPrompt() = s(R.string.chat_suggest_web_prompt)
        override fun memoryTitle() = s(R.string.chat_suggest_memory)
        override fun memoryPrompt() = s(R.string.chat_suggest_memory_prompt)
    }
}
