package atom.voice

import atom.voice.live.LiveCamera
import atom.voice.live.LiveFrame
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull

class LiveCameraTest {
    @AfterTest
    fun off() = LiveCamera.show(false)

    @Test
    fun closedCameraLeavesTheScreen() {
        LiveCamera.offer(byteArrayOf(1), now = 1_000)
        assertNull(LiveCamera.frame(now = 1_100), "the screen is sent while the camera view is closed")
    }

    @Test
    fun openCameraStandsInForTheScreen() {
        LiveCamera.show(true)
        assertEquals(LiveFrame.Same, LiveCamera.frame(now = 1_000), "nothing yet: the last picture stands")
        LiveCamera.offer(byteArrayOf(7, 8), now = 2_000)
        assertContentEquals(byteArrayOf(7, 8), assertIs<LiveFrame.Image>(LiveCamera.frame(now = 2_500)).jpeg)
        assertEquals(LiveFrame.Same, LiveCamera.frame(now = 9_000), "a stalled camera sends nothing new")
    }

    @Test
    fun closingDropsTheLastPicture() {
        LiveCamera.show(true)
        LiveCamera.offer(byteArrayOf(5), now = 1_000)
        LiveCamera.show(false)
        LiveCamera.show(true)
        assertEquals(LiveFrame.Same, LiveCamera.frame(now = 1_100))
    }
}
