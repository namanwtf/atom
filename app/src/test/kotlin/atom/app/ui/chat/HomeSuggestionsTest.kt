package atom.app.ui.chat

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class HomeSuggestionsTest {
    private object Copy : HomeCopy {
        override fun openTitle(app: String) = "Open $app"
        override fun openPrompt(app: String) = "Open $app"
        override fun catchUpTitle(app: String) = "Catch up in $app"
        override fun catchUpPrompt(app: String) = "Open $app and show what is new"
        override fun continueTitle(topic: String) = "Continue: $topic"
        override fun continuePrompt(topic: String) = "Continue $topic"
        override fun morningTitle() = "Morning catch-up"
        override fun morningPrompt() = "morning"
        override fun eveningTitle() = "Tomorrow"
        override fun eveningPrompt() = "evening"
        override fun screenTitle() = "Screen"
        override fun screenPrompt() = "screen"
        override fun storageTitle() = "Storage"
        override fun storagePrompt() = "storage"
        override fun webTitle() = "Web"
        override fun webPrompt() = "web"
        override fun memoryTitle() = "Memory"
        override fun memoryPrompt() = "memory"
    }

    private val installed = listOf(
        InstalledApp("a.maps", "Maps"),
        InstalledApp("a.music", "Music"),
        InstalledApp("a.notes", "Notes"),
        InstalledApp("a.mail", "Mail"),
    )

    private fun signals(
        usage: List<String> = emptyList(),
        recents: List<String> = emptyList(),
        hour: Int = 14,
        granted: Boolean = usage.isNotEmpty(),
        apps: List<InstalledApp> = installed,
    ) = HomeSignals(apps, usage, recents, hour, granted)

    private fun build(s: HomeSignals) = HomeSuggestions.build(s, Copy)

    @Test
    fun neverNamesAnAppThatIsNotInstalled() {
        val out = build(signals(usage = listOf("a.whatsapp", "a.maps", "a.ghost", "a.music")))
        val text = out.joinToString(" ") { it.title + " " + it.prompt }
        assertFalse(text.contains("whatsapp", ignoreCase = true))
        assertFalse(text.contains("ghost", ignoreCase = true))
        assertTrue(text.contains("Maps"))
    }

    @Test
    fun noAppAtAllWhenNothingIsInstalled() {
        val out = build(signals(usage = listOf("a.maps"), apps = emptyList()))
        assertTrue(out.none { it.kind == HomeKind.App })
        assertEquals(HomeSuggestions.COUNT, out.size)
    }

    @Test
    fun usesTheTopUsedAppsInOrder() {
        val out = build(signals(usage = listOf("a.notes", "a.mail", "a.maps")))
        val apps = out.filter { it.kind == HomeKind.App }
        assertEquals("Open Notes", apps[0].title)
        assertEquals("Catch up in Mail", apps[1].title)
        assertEquals("Open Maps", apps[2].title)
    }

    @Test
    fun fallsBackToGeneralAbilitiesWithNoSignal() {
        val out = build(signals(hour = 2))
        assertEquals(listOf(HomeKind.Screen, HomeKind.Storage, HomeKind.Web, HomeKind.Memory), out.map { it.kind })
    }

    @Test
    fun recentConversationsOfferAContinue() {
        val out = build(signals(recents = listOf("Plan Lisbon trip", "  ", "Plan Lisbon trip")))
        val cont = out.filter { it.kind == HomeKind.Continue }
        assertEquals(1, cont.size)
        assertEquals("Continue: Plan Lisbon trip", cont[0].title)
    }

    @Test
    fun longTopicsAreShortenedOnTheCardButKeptInThePrompt() {
        val long = "Compare every phone plan available this year"
        val c = build(signals(recents = listOf(long))).first { it.kind == HomeKind.Continue }
        assertTrue(c.title.endsWith("…"))
        assertEquals("Continue $long", c.prompt)
    }

    @Test
    fun timeOfDayFramesTheDay() {
        assertTrue(build(signals(hour = 8)).any { it.kind == HomeKind.Morning })
        assertTrue(build(signals(hour = 20)).any { it.kind == HomeKind.Evening })
        assertTrue(build(signals(hour = 14)).none { it.kind == HomeKind.Morning || it.kind == HomeKind.Evening })
    }

    @Test
    fun countIsStableAndThereAreNoDuplicates() {
        val cases = listOf(
            signals(),
            signals(usage = listOf("a.maps", "a.maps", "a.music", "a.notes", "a.mail"), recents = listOf("One", "Two", "Three")),
            signals(usage = listOf("a.maps"), recents = listOf("One"), hour = 9),
            signals(recents = listOf("One", "one", "ONE"), hour = 21),
        )
        for (s in cases) {
            val out = build(s)
            assertEquals(HomeSuggestions.COUNT, out.size)
            assertEquals(out.size, out.map { it.prompt }.toSet().size)
            assertEquals(out.size, out.map { it.title }.toSet().size)
        }
    }

    @Test
    fun theSameInputsGiveTheSameChips() {
        val s = signals(usage = listOf("a.maps", "a.music"), recents = listOf("One"), hour = 7)
        assertEquals(build(s), build(s))
    }
}
