package atom.device

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class SettleDetectorTest {
    @Test
    fun staticScreenSettlesAfterInitialQuietWindow() = runTest {
        val d = SettleDetector()
        assertTrue(d.awaitSettle())
        assertEquals(500, currentTime)
    }

    @Test
    fun burstThenQuietSettlesShortlyAfterLastEvent() = runTest {
        val d = SettleDetector()
        launch { repeat(10) { delay(100); d.signal() } } // events at 100..1000ms
        assertTrue(d.awaitSettle())
        assertEquals(1000 + 350, currentTime)
    }

    @Test
    fun continuousChangesHitTheCap() = runTest {
        val d = SettleDetector()
        val job = launch { while (true) { delay(100); d.signal() } }
        assertFalse(d.awaitSettle())
        assertEquals(3000, currentTime)
        job.cancel()
    }

    @Test
    fun aQuickWaitHasItsOwnShorterCap() = runTest {
        val d = SettleDetector()
        val job = launch { while (true) { delay(100); d.signal() } }
        assertFalse(d.awaitSettleDetailed(initialQuietMs = 250, capMs = 1_500).settled)
        assertEquals(1500, currentTime)
        job.cancel()
    }

    @Test
    fun eventsBeforeTheCallDoNotCount() = runTest {
        val d = SettleDetector()
        repeat(5) { d.signal() }
        assertTrue(d.awaitSettle())
        assertEquals(500, currentTime)
    }

    @Test
    fun slowFirstReactionIsCaughtByLongerInitialWindow() = runTest {
        val d = SettleDetector()
        launch { delay(450); d.signal(); delay(200); d.signal() }
        assertTrue(d.awaitSettle())
        assertEquals(650 + 350, currentTime)
    }

    @Test
    fun beforeAnActionAStillScreenIsNotWaitedFor() = runTest {
        val d = SettleDetector(clock = { currentTime })
        assertTrue(d.awaitQuietBefore())
        assertEquals(0, currentTime)
    }

    @Test
    fun beforeAnActionAScreenStillLoadingIsWaitedFor() = runTest {
        val d = SettleDetector(clock = { currentTime })
        d.signal() // at 0
        launch { repeat(3) { delay(200); d.signal() } } // 200, 400, 600
        assertTrue(d.awaitQuietBefore())
        assertEquals(600 + 350, currentTime)
    }

    @Test
    fun beforeAnActionTheWaitIsCapped() = runTest {
        val d = SettleDetector(clock = { currentTime })
        d.signal()
        val job = launch { while (true) { delay(100); d.signal() } }
        assertFalse(d.awaitQuietBefore(capMs = 1_000))
        assertEquals(1_000, currentTime)
        job.cancel()
    }

    @Test
    fun theSettleSaysWhichAppsSentEvents() = runTest {
        val d = SettleDetector()
        d.signal("com.android.settings") // before the wait: not counted
        launch { delay(100); d.signal("com.android.systemui"); delay(100); d.signal("com.android.systemui") }
        val s = d.awaitSettleDetailed()
        assertTrue(s.changed)
        assertEquals(setOf("com.android.systemui"), s.packages)
        assertFalse(s.changedApart(setOf("com.android.systemui")))

        launch { delay(100); d.signal("com.android.settings") }
        assertEquals(setOf("com.android.settings"), d.awaitSettleDetailed().packages)
    }
}
