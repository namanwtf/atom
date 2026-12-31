package atom.app.linked

import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.Test

class LinkRetryTest {
    @Test
    fun screenOnWaitsTheGap() {
        assertEquals(15_000L, LinkRetry.waitMs(15_000L, screenOn = true))
    }

    @Test
    fun screenOffWaitsForTheNetworkOrTheScreenOnly() {
        // A computer left off overnight: no try every 5 minutes all night.
        assertNull(LinkRetry.waitMs(LinkedService.MAX_GAP_MS, screenOn = false))
    }

    @Test
    fun gapDoublesUpToTheMaximum() {
        assertEquals(30_000L, LinkRetry.next(15_000L))
        assertEquals(LinkedService.MAX_GAP_MS, LinkRetry.next(LinkedService.MAX_GAP_MS))
        assertEquals(LinkedService.MAX_GAP_MS, LinkRetry.next(4 * 60_000L))
    }
}
