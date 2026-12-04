package atom.app.ui.chat

/** What a home chip is about; the screen picks its icon from this. */
internal enum class HomeKind { App, Continue, Morning, Evening, Screen, Storage, Web, Memory }

/** One home chip: the short [title] shown on the card and the [prompt] sent when it is tapped. */
internal data class HomeSuggestion(val kind: HomeKind, val title: String, val prompt: String)

/** An app that is installed and launchable on this phone. */
internal data class InstalledApp(val packageName: String, val label: String)

/** Everything the builder knows about the user. Plain data: no Android types. */
internal data class HomeSignals(
    val installed: List<InstalledApp>,
    /** Package names, the most used first (empty without usage access). */
    val usageRanked: List<String>,
    /** Titles of past conversations, the most recent first. */
    val recentTitles: List<String>,
    val hourOfDay: Int,
    val usageAccessGranted: Boolean,
)

/** The wording of every chip, so the builder stays free of resources and translates with the app. */
internal interface HomeCopy {
    fun openTitle(app: String): String
    fun openPrompt(app: String): String
    fun catchUpTitle(app: String): String
    fun catchUpPrompt(app: String): String
    fun continueTitle(topic: String): String
    fun continuePrompt(topic: String): String
    fun morningTitle(): String
    fun morningPrompt(): String
    fun eveningTitle(): String
    fun eveningPrompt(): String
    fun screenTitle(): String
    fun screenPrompt(): String
    fun storageTitle(): String
    fun storagePrompt(): String
    fun webTitle(): String
    fun webPrompt(): String
    fun memoryTitle(): String
    fun memoryPrompt(): String
}

/**
 * Builds the home chips from what the user really does: the apps they open most (only ones that are installed),
 * the conversations they ran last, and the time of day. General ATOM abilities fill the remaining slots, so the
 * list is always [COUNT] long and never names an app the phone does not have.
 */
internal object HomeSuggestions {
    const val COUNT = 4
    private const val TOPIC_MAX = 24

    fun build(signals: HomeSignals, copy: HomeCopy): List<HomeSuggestion> {
        val byPackage = signals.installed
            .filter { it.label.isNotBlank() }
            .associateBy { it.packageName }
        // Usage order, restricted to installed apps; one entry per label so two packages never read the same.
        val apps = signals.usageRanked.asSequence()
            .distinct()
            .mapNotNull { byPackage[it] }
            .distinctBy { it.label.lowercase() }
            .toList()
        val topics = signals.recentTitles.asSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinctBy { it.lowercase() }
            .toList()

        val candidates = buildList {
            apps.getOrNull(0)?.let { add(HomeSuggestion(HomeKind.App, copy.openTitle(it.label), copy.openPrompt(it.label))) }
            topics.getOrNull(0)?.let { add(topic(it, copy)) }
            timeOfDay(signals.hourOfDay, copy)?.let { add(it) }
            apps.getOrNull(1)?.let { add(HomeSuggestion(HomeKind.App, copy.catchUpTitle(it.label), copy.catchUpPrompt(it.label))) }
            apps.getOrNull(2)?.let { add(HomeSuggestion(HomeKind.App, copy.openTitle(it.label), copy.openPrompt(it.label))) }
            topics.getOrNull(1)?.let { add(topic(it, copy)) }
            add(HomeSuggestion(HomeKind.Screen, copy.screenTitle(), copy.screenPrompt()))
            add(HomeSuggestion(HomeKind.Storage, copy.storageTitle(), copy.storagePrompt()))
            add(HomeSuggestion(HomeKind.Web, copy.webTitle(), copy.webPrompt()))
            add(HomeSuggestion(HomeKind.Memory, copy.memoryTitle(), copy.memoryPrompt()))
        }
        return candidates.distinctBy { it.prompt }.take(COUNT)
    }

    private fun topic(title: String, copy: HomeCopy): HomeSuggestion {
        val short = if (title.length <= TOPIC_MAX) title else title.take(TOPIC_MAX - 1).trimEnd() + "…"
        return HomeSuggestion(HomeKind.Continue, copy.continueTitle(short), copy.continuePrompt(title))
    }

    private fun timeOfDay(hour: Int, copy: HomeCopy): HomeSuggestion? = when (hour) {
        in 5..11 -> HomeSuggestion(HomeKind.Morning, copy.morningTitle(), copy.morningPrompt())
        in 18..23 -> HomeSuggestion(HomeKind.Evening, copy.eveningTitle(), copy.eveningPrompt())
        else -> null
    }
}
