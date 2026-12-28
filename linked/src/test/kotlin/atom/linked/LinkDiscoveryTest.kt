package atom.linked

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class LinkDiscoveryTest {
    private val fp = ByteArray(Fingerprints.BYTES) { (it * 7).toByte() }
    private val hex = Fingerprints.hex(fp)

    @Test
    fun theNameIsShortAndTheSameFromBothEnds() {
        assertEquals("atom-" + hex.take(12), LinkDiscovery.instanceName(fp))
        assertEquals(LinkDiscovery.instanceName(fp), LinkDiscovery.instanceName(hex.uppercase()))
    }

    @Test
    fun onlyTheWholeRightFingerprintMatches() {
        assertTrue(LinkDiscovery.matches(hex, hex))
        assertTrue(LinkDiscovery.matches(hex, hex.uppercase()))
        assertFalse(LinkDiscovery.matches(hex, null))
        assertFalse(LinkDiscovery.matches(hex, hex.take(12)))
        assertFalse(LinkDiscovery.matches(hex, hex.dropLast(1) + if (hex.last() == '0') "1" else "0"))
    }
}
