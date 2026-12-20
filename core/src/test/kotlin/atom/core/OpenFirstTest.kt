package atom.core

import atom.core.agent.AppNotes
import atom.core.agent.OpenFirst
import atom.core.agent.Replay
import atom.core.tool.ToolResult
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** A request that starts by opening an app by its name gets that app opened before the model's first call. */
class OpenFirstTest {
    @Test
    fun theAppNameAtTheStartIsRead() {
        assertEquals("Settings", OpenFirst.appName("Open the Settings app and tap Network & internet"))
        assertEquals("whatsapp", OpenFirst.appName("open whatsapp and send hi to mom"))
        assertEquals("YouTube", OpenFirst.appName("Please open YouTube"))
        assertEquals("Google Maps", OpenFirst.appName("Can you launch Google Maps, then search for coffee"))
        assertEquals("clock", OpenFirst.appName("open my clock app then set an alarm"))
    }

    @Test
    fun whatIsLeftAfterOpeningIsKept() {
        assertEquals("tap Network & internet", OpenFirst.rest("Open the Settings app and tap Network & internet"))
        assertEquals("send hi to mom", OpenFirst.rest("open whatsapp and then send hi to mom."))
        assertEquals("search for coffee", OpenFirst.rest("Can you launch Google Maps, then search for coffee"))
        assertEquals("", OpenFirst.rest("Please open YouTube"))
        assertEquals("", OpenFirst.rest("open settings."))
    }

    @Test
    fun onlyAnExactInstalledNameCounts() {
        val labels = listOf("Settings", "WhatsApp", "YouTube", "Phone", "Maps", "YouTube Music")
        assertEquals("Settings", OpenFirst.match("Settings", labels))
        assertEquals("WhatsApp", OpenFirst.match("whatsapp", labels))
        assertEquals("YouTube Music", OpenFirst.match("youtubemusic", labels))
        assertNull(OpenFirst.match("Google Maps", labels))
        // Not apps: nothing is opened for these.
        listOf("start a timer for 5 minutes", "open my last email", "open the door", "what is open now", "Opening hours of the bank")
            .forEach { r -> assertNull(OpenFirst.appName(r)?.let { OpenFirst.match(it, labels) }, r) }
        assertNull(OpenFirst.match("Phone", labels + "phone"))
    }

    @Test
    fun theModelIsToldWhatWasOpened() {
        val r = assertNotNull(Replay.opening("Settings"))
        assertEquals("open_app", r.steps.single().first.name)
        assertEquals("""{"app":"Settings"}""", r.steps.single().first.argumentsJson)
        val ok = r.noteAfter(listOf("open the app Settings"))
        assertTrue(ok.startsWith("[ATOM opened Settings") && "whole request" in ok, ok)
        // What is left of the request is named, so the model takes it on instead of answering.
        val withRest = assertNotNull(Replay.opening("Settings", left = OpenFirst.rest("Open the Settings app and send feedback")))
        val next = withRest.noteAfter(listOf("open the app Settings"))
        assertTrue("Still to do: \"send feedback\"" in next && "whole request" !in next, next)
        val failed = r.noteAfter(listOf("open the app Settings (this one did not work)"))
        assertTrue(failed.startsWith("[ATOM tried to open Settings first") && "another way" in failed, failed)
        // The note never reaches what the user reads.
        assertEquals("Network & internet is open.", AppNotes.stripEchoes("Network & internet is open.\n\n$ok"))
        assertNull(Replay.opening(" "))
    }

    @Test
    fun namedTapsAreReadFromWhatIsLeft() {
        assertEquals(listOf("Network & internet") to "", OpenFirst.taps("tap Network & internet"))
        assertEquals(listOf("Sound and vibration") to "", OpenFirst.taps("tap Sound and vibration"))
        assertEquals(listOf("Wi-Fi") to "type home", OpenFirst.taps("tap Wi-Fi and then type home"))
        assertEquals(listOf("Wi-Fi") to "type home", OpenFirst.taps("tap Wi-Fi and type home"))
        assertEquals(listOf("Network & internet", "Internet") to "", OpenFirst.taps("tap Network & internet, then tap Internet"))
        assertEquals(listOf("About phone") to "", OpenFirst.taps("press on the About phone option."))
        assertEquals(listOf("Battery") to "", OpenFirst.taps("click \"Battery\""))
        // Not a plain name: the model does these.
        assertEquals(emptyList<String>() to "tap the first result", OpenFirst.taps("tap the first result"))
        assertEquals(emptyList<String>() to "tap it", OpenFirst.taps("tap it"))
        assertEquals(emptyList<String>() to "send hi to mom", OpenFirst.taps("send hi to mom"))
        assertEquals(emptyList<String>() to "", OpenFirst.taps(""))
        assertEquals(3, OpenFirst.taps("tap A1 and tap B1 and tap C1 and tap D1").first.size)
    }

    @Test
    fun namedTapsRunAfterTheAppOpens() {
        val r = assertNotNull(Replay.opening("Settings", left = OpenFirst.rest("Open the Settings app and tap Network & internet")))
        assertEquals(listOf("open_app", "tap"), r.steps.map { it.first.name })
        assertEquals("""{"id":"Network & internet"}""", r.steps[1].first.argumentsJson)
        assertEquals(2, r.steps.map { it.first.id }.distinct().size)
        // Both worked: the model is told to answer and do nothing more.
        val all = r.noteAfter(listOf("open the app Settings", "tap \"Network & internet\""))
        assertTrue(all.startsWith("[ATOM opened Settings and then did: tap \"Network & internet\"") && "whole request" in all && "do nothing more" in all, all)
        // The tap did not work: the model is told to do it.
        val failed = r.noteAfter(listOf("open the app Settings", "tap \"Network & internet\" (this one did not work)"))
        assertTrue("Still to do: \"tap Network & internet\"" in failed && "whole request" !in failed, failed)
        // The tap never ran (no tap tool in this run): still to do as well.
        val notRun = r.noteAfter(listOf("open the app Settings"))
        assertTrue("Still to do: \"tap Network & internet\"" in notRun, notRun)
        // Opening failed: the taps are left to the model with the rest.
        val noApp = r.noteAfter(listOf("open the app Settings (this one did not work)"))
        assertTrue(noApp.startsWith("[ATOM tried to open Settings first"), noApp)
        // What comes after the taps is still to do.
        val more = assertNotNull(Replay.opening("Settings", left = "tap Wi-Fi and then type home"))
        val after = more.noteAfter(listOf("open the app Settings", "tap \"Wi-Fi\""))
        assertTrue("Still to do: \"type home\"" in after, after)
        assertEquals("Wi-Fi is open.", AppNotes.stripEchoes("Wi-Fi is open.\n\n$all"))
    }

    @Test
    fun theOneWebAddressIsRead() {
        assertEquals("https://example.com", OpenFirst.url("Open the agent browser and summarize the top story on https://example.com.", browsing = true))
        assertEquals("https://example.com/a?b=1", OpenFirst.url("What does https://example.com/a?b=1 say?"))
        assertEquals("https://example.com/x", OpenFirst.url("Summarize (https://example.com/x)"))
        // None, or two different ones: the model chooses.
        assertNull(OpenFirst.url("Summarize the top story on example.com"))
        assertNull(OpenFirst.url("Compare https://example.com and https://example.org"))
        // Only opening it is the phone's browser's job, unless the agent browser is asked for.
        assertNull(OpenFirst.url("Open https://example.com"))
        assertNull(OpenFirst.url("go to https://example.com please"))
        assertEquals("https://example.com", OpenFirst.url("Open https://example.com", browsing = true))
        // Another app or the phone's own browser is asked for.
        assertNull(OpenFirst.url("Read https://example.com in Chrome"))
        assertNull(OpenFirst.url("Summarize https://youtube.com/watch?v=1 in the YouTube app"))
        assertNull(OpenFirst.url("open https://example.com in my phone's browser and read it"))
    }

    @Test
    fun theWebAddressOpensBeforeTheModel() {
        val r = assertNotNull(Replay.page("browser_open", "https://example.com"))
        assertEquals(listOf("browser_open"), r.steps.map { it.first.name })
        assertEquals("""{"url":"https://example.com"}""", r.steps[0].first.argumentsJson)
        assertNull(Replay.page("read_page", " "))
        // A page's text is not read for an outcome: only an error counts against it.
        assertTrue(r.stepWorked(ToolResult.ok("Title: Example Domain. Outcome: submitted, unconfirmed.")))
        assertFalse(r.stepWorked(ToolResult.error("Could not load the page.")))
        val ok = r.noteAfter(listOf("open the page https://example.com"))
        assertTrue(ok.startsWith("[ATOM opened https://example.com for this request") && "Do not search the web" in ok, ok)
        val failed = r.noteAfter(listOf("open the page https://example.com (this one did not work)"))
        assertTrue(failed.startsWith("[ATOM tried to open https://example.com first") && "another way" in failed, failed)
        assertEquals("The page says hello.", AppNotes.stripEchoes("The page says hello.\n\n$ok"))
    }
}
