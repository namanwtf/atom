package atom.device.screen

import atom.core.tool.SensitiveTaps
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** A tap by id, by coordinates or by area finds the element it would hit, so a Pay button is caught every way. */
class TapTargetsTest {
    private val screen = mapOf(
        "n1" to Box(0, 0, 1080, 2400),
        "n2" to Box(40, 2100, 1040, 2260),
        "n3" to Box(60, 300, 1020, 420),
        "n4" to Box(0, 0, 0, 0),
    )
    private val labels = mapOf("n1" to "Checkout", "n2" to "Pay ₹499", "n3" to "Cart (2 items)", "n4" to "Hidden")

    @AfterTest
    fun clear() = TapTargets.clear()

    @Test
    fun findsTheSmallestElementUnderAPoint() {
        TapTargets.remember(screen, labels, "com.shop")
        assertEquals("Pay ₹499", TapTargets.labelAt(540, 2180))
        assertEquals("Cart (2 items)", TapTargets.labelAt(500, 350))
        assertEquals("Checkout", TapTargets.labelAt(10, 1000))
        assertNull(TapTargets.labelAt(2000, 3000))
        assertEquals("com.shop", TapTargets.app)
        assertEquals(SensitiveTaps.Kind.Payment, SensitiveTaps.kind(TapTargets.labelAt(540, 2180)))
    }

    @Test
    fun findsByIdAndByArea() {
        TapTargets.remember(screen, labels, null)
        assertEquals("Pay ₹499", TapTargets.labelOf("n2"))
        assertEquals("Pay ₹499", TapTargets.labelOf("#2"))
        assertNull(TapTargets.labelOf("n4"), "an element with no size is not kept")
        assertEquals(listOf("Pay ₹499"), TapTargets.labelsIn(Box(0, 2000, 1080, 2400)))
    }

    @Test
    fun drawnTextReadFromThePictureIsCheckedToo() {
        // A game or web page: the outline has one big element, the picture shows "Pay now" drawn inside it.
        TapTargets.remember(mapOf("n1" to Box(0, 0, 1080, 2400)), mapOf("n1" to "Game"), "com.game")
        TapTargets.rememberPicture(listOf(Box(400, 1800, 680, 1880) to "Pay now"))
        val hit = TapTargets.labelsAt(540, 1840)
        assertEquals(listOf("Game", "Pay now"), hit)
        assertEquals(SensitiveTaps.Kind.Payment, hit.firstNotNullOf { SensitiveTaps.kind(it) })
        assertEquals(listOf("Game", "Pay now"), TapTargets.labelsIn(Box(0, 0, 1080, 2400)))
        // The next read of the screen drops the old picture's lines.
        TapTargets.remember(mapOf("n1" to Box(0, 0, 1080, 2400)), mapOf("n1" to "Game"), "com.game")
        assertEquals(listOf("Game"), TapTargets.labelsAt(540, 1840))
    }

    @Test
    fun clearedBetweenTasks() {
        TapTargets.remember(screen, labels, "com.shop")
        TapTargets.clear()
        assertNull(TapTargets.labelAt(540, 2180))
        assertEquals("", TapTargets.app)
    }
}
