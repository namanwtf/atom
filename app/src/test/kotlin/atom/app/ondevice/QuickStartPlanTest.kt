package atom.app.ondevice

import atom.app.ondevice.QuickStartPlan.Net
import atom.app.ondevice.QuickStartPlan.NetDecision
import atom.models.ModelCatalog
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class QuickStartPlanTest {
    private val mb = 1024L * 1024

    @Test
    fun phonesWithSixGbOrMoreGetTheEverydayModelAndSmallerPhonesTheTinyOne() {
        assertEquals(QuickStartPlan.EVERYDAY, QuickStartPlan.pickModel(6).id)
        assertEquals(QuickStartPlan.EVERYDAY, QuickStartPlan.pickModel(12).id)
        assertEquals(QuickStartPlan.TINY, QuickStartPlan.pickModel(4).id)
        assertEquals(QuickStartPlan.TINY, QuickStartPlan.pickModel(2).id)
    }

    @Test
    fun bothPicksAreInTheCatalogUngatedAndChecked() {
        listOf(QuickStartPlan.EVERYDAY, QuickStartPlan.TINY).forEach { id ->
            val m = ModelCatalog.byId(id)
            requireNotNull(m) { "$id is not in the catalog" }
            assertFalse(m.gated)
            assertTrue(m.sha256 != null)
        }
    }

    @Test
    fun withoutThePicksTheSmallestFittingUngatedModelIsUsed() {
        val rest = ModelCatalog.curated.filterNot { it.id == QuickStartPlan.EVERYDAY || it.id == QuickStartPlan.TINY }
        val pick = QuickStartPlan.pickModel(4, rest)
        assertFalse(pick.gated)
        assertTrue(pick.minRamGb <= 4)
    }

    @Test
    fun wifiGoesAheadAndSmallMobileDownloadsDoToo() {
        assertEquals(NetDecision.Go(wifiOnly = true), QuickStartPlan.network(Net.Unmetered, 3_000 * mb, null))
        assertEquals(NetDecision.Go(wifiOnly = false), QuickStartPlan.network(Net.Metered, 150 * mb, null))
        assertEquals(NetDecision.Go(wifiOnly = false), QuickStartPlan.network(Net.Metered, 200 * mb, null))
    }

    @Test
    fun bigMobileDownloadsAskFirstAndTheAnswerIsKept() {
        assertEquals(NetDecision.AskMobile(201 * mb), QuickStartPlan.network(Net.Metered, 201 * mb, null))
        assertEquals(NetDecision.Go(wifiOnly = false), QuickStartPlan.network(Net.Metered, 2_600 * mb, true))
        assertEquals(NetDecision.Go(wifiOnly = true), QuickStartPlan.network(Net.Metered, 2_600 * mb, false))
    }

    @Test
    fun noNetworkFailsUnlessTheUserChoseToWaitForWifiOrNothingIsLeftToFetch() {
        assertEquals(NetDecision.NoNetwork, QuickStartPlan.network(Net.None, 600 * mb, null))
        assertEquals(NetDecision.Go(wifiOnly = true), QuickStartPlan.network(Net.None, 600 * mb, false))
        assertEquals(NetDecision.Go(wifiOnly = false), QuickStartPlan.network(Net.None, 0, null))
    }

    @Test
    fun bytesNeededCountsOnlyWhatIsMissing() {
        val m = QuickStartPlan.pickModel(8)
        assertEquals(32 * mb + m.sizeBytes, QuickStartPlan.bytesNeeded(false, 32 * mb, false, m))
        assertEquals(QuickStartPlan.PACK_ESTIMATE_BYTES + m.sizeBytes, QuickStartPlan.bytesNeeded(false, null, false, m))
        assertEquals(m.sizeBytes, QuickStartPlan.bytesNeeded(true, 32 * mb, false, m))
        assertEquals(0L, QuickStartPlan.bytesNeeded(true, null, true, m))
    }

    @Test
    fun storageKeepsAMarginFree() {
        assertTrue(QuickStartPlan.enoughStorage(3_200 * mb, 2_600 * mb))
        assertFalse(QuickStartPlan.enoughStorage(2_900 * mb, 2_600 * mb))
    }

    @Test
    fun progressIsOneNumberOverPackAndModelAndNeverClaimsDoneEarly() {
        assertEquals(0, QuickStartPlan.percent(0, 100, 0, 900))
        assertEquals(10, QuickStartPlan.percent(100, 100, 0, 900))
        assertEquals(55, QuickStartPlan.percent(100, 100, 450, 900))
        assertEquals(99, QuickStartPlan.percent(100, 100, 900, 900))
        assertEquals(0, QuickStartPlan.percent(0, 0, 0, 0))
    }
}
