package atom.device.screen

import atom.ui.feature.PhonePace
import atom.ui.feature.TapPointer
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** A spoken request works the phone at the quick pace only while it runs, and the tap pointer barely pauses then. */
@OptIn(ExperimentalCoroutinesApi::class)
class PhonePaceTest {
    @AfterTest
    fun reset() {
        PhonePace.end("voice")
        PhonePace.end("other")
        TapPointer.listen(0)
    }

    @Test
    fun quickOnlyWhileTheSpokenRunLasts() {
        assertFalse(PhonePace.quick)
        PhonePace.startQuick("voice")
        assertTrue(PhonePace.quick)
        // Another run ending does not end the spoken one's pace.
        PhonePace.end("other")
        assertTrue(PhonePace.quick)
        PhonePace.end("voice")
        assertFalse(PhonePace.quick)
    }

    @Test
    fun thePointerBarelyPausesForASpokenRequest() = runTest {
        TapPointer.listen(600)
        TapPointer.aimAt(0, 0, 100, 100, "Messages")
        assertEquals(600, currentTime)
        PhonePace.startQuick("voice")
        TapPointer.aimAt(0, 0, 100, 100, "Messages")
        assertEquals(720, currentTime)
    }
}
