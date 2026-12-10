package atom.app.data

import android.content.Context
import android.util.Log
import atom.app.AppGraph
import atom.app.agent.LearnedSteps
import atom.app.today.TodayPrefs
import atom.context.notifications.Notifications
import atom.core.io.AtRest
import atom.extend.ExtendFeature

/**
 * Once per start, off the main thread: seals what an earlier version saved in plain text (chats, memory, learned
 * routines, the notification history, the day story, the photos kept with chats). Each store seals under its own lock; anything already sealed is
 * skipped, so after the first run this only lists files. Routines and character story memory are sealed by their own
 * next save.
 */
internal object SealOld {
    suspend fun run(context: Context, graph: AppGraph) {
        if (!AtRest.ready()) return
        val chats = runCatching { graph.conversations.sealOld() }.getOrDefault(0)
        val memory = runCatching { ExtendFeature.sealOldMemory(context) }.getOrDefault(false)
        val steps = runCatching { synchronized(LearnedSteps.lock) { AtRest.sealInPlace(LearnedSteps.file(context)) } }.getOrDefault(false)
        val notices = runCatching { Notifications.history(context).sealOld() }.getOrDefault(0)
        val images = runCatching { Attachments.sealOld(context) }.getOrDefault(0)
        runCatching {
            val today = TodayPrefs(context)
            val story = today.story
            if (story.isNotEmpty()) today.story = story
        }
        if (chats > 0 || memory || steps || notices > 0 || images > 0) {
            Log.i("SealOld", "sealed $chats chats, memory=$memory, steps=$steps, $notices notifications, $images images")
        }
    }
}
