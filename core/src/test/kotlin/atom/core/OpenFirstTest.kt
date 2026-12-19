package atom.core

import atom.core.agent.AppNotes
import atom.core.agent.OpenFirst
import atom.core.agent.Replay
import kotlin.test.Test
import kotlin.test.assertEquals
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
        assertTrue(ok.startsWith("[ATOM opened Settings first") && "whole request" in ok, ok)
        val failed = r.noteAfter(listOf("open the app Settings (this one did not work)"))
        assertTrue(failed.startsWith("[ATOM tried to open Settings first") && "another way" in failed, failed)
        // The note never reaches what the user reads.
        assertEquals("Network & internet is open.", AppNotes.stripEchoes("Network & internet is open.\n\n$ok"))
        assertNull(Replay.opening(" "))
    }
}
