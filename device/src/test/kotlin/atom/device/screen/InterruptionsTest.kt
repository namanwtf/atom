package atom.device.screen

import kotlin.test.Test
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class InterruptionsTest {
    @Test
    fun aRatingPromptNamesTheButtonThatClosesIt() {
        val hint = assertNotNull(Interruptions.hint("com.shop", mapOf("n3" to "Enjoying Shop?", "n4" to "Rate us", "n5" to "Not now")))
        assertTrue("n5 \"Not now\"" in hint, hint)
        assertTrue("Enjoying Shop?" in hint, hint)
    }

    @Test
    fun updateAndNotificationNags() {
        assertNotNull(Interruptions.hint("a", mapOf("n1" to "Update available", "n2" to "Later", "n3" to "Update")))
        assertNotNull(Interruptions.hint("a", mapOf("n1" to "Turn on notifications?", "n2" to "No thanks")))
    }

    @Test
    fun permissionDialogsGetTheirOwnNote() {
        val hint = assertNotNull(Interruptions.hint("com.google.android.permissioncontroller", mapOf("n1" to "Allow Shop to access your contacts?")))
        assertTrue("permission" in hint)
    }

    @Test
    fun ordinaryScreensHaveNoNote() {
        assertNull(Interruptions.hint("com.android.settings", mapOf("n1" to "Network & internet", "n2" to "Cancel")))
        assertNull(Interruptions.hint("a", mapOf("n1" to "Generate report", "n2" to "Corporate plans", "n3" to "Close")), "words inside words do not count")
        assertNull(Interruptions.hint("a", mapOf("n1" to "Rate this app")), "no button to close it: part of the page")
    }
}
