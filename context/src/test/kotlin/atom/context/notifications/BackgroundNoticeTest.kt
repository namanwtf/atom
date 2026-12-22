package atom.context.notifications

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** "What was my last notification?" means a real one, not the system's keyboard notice or a media player. */
class BackgroundNoticeTest {
    private fun bg(pkg: String, ongoing: Boolean = false, foreground: Boolean = false, summary: Boolean = false, category: String? = null) =
        isBackgroundNotice(pkg, ongoing, foreground, summary, category)

    @Test
    fun systemOngoingAtomAndSummariesAreBackground() {
        // The phone test's newest notice: Android System, "AT Translated Set 2 keyboard configured".
        assertTrue(bg("android"))
        assertTrue(bg("com.android.systemui"))
        assertTrue(bg("com.spotify.music", ongoing = true, category = "transport"))
        assertTrue(bg("com.example.vpn", foreground = true))
        assertTrue(bg("com.whatsapp", summary = true))
        assertTrue(bg("io.github.namanwtf.atom.debug"))
        assertTrue(bg("io.github.namanwtf.atom.ondevice"))
        assertTrue(bg("com.example.backup", category = "progress"))
    }

    @Test
    fun ordinaryNotificationsAreNot() {
        assertFalse(bg("com.android.chrome"))
        assertFalse(bg("com.whatsapp", category = "msg"))
        assertFalse(bg("com.google.android.gm"))
        assertFalse(bg("com.example.shop", category = null))
        // A notice the shell posts (the phone test's "Dinner — Pizza at 8") is a real one; its bug-report progress is not.
        assertFalse(bg("com.android.shell"))
        assertTrue(bg("com.android.shell", ongoing = true, category = "progress"))
    }
}
