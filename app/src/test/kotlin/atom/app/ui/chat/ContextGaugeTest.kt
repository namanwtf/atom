package atom.app.ui.chat

import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * The composer's context gauge. Drawn as a thin open arc on a faint track it looked like a loading spinner next to the
 * mic, so a stopped run seemed to still be working; it is now a filled wedge inside a full outline.
 */
class ContextGaugeTest {
    @Test
    fun theWedgeFollowsTheShareUsed() {
        assertEquals(0f, ContextGauge.sweep(0f))
        assertEquals(180f, ContextGauge.sweep(0.5f))
        assertEquals(360f, ContextGauge.sweep(1f))
        assertEquals(360f, ContextGauge.sweep(1.7f), "never more than the whole circle")
        assertEquals(0f, ContextGauge.sweep(-0.2f))
        assertEquals(-90f, ContextGauge.START_ANGLE, "filled from the top")
    }

    @Test
    fun colourLevels() {
        assertEquals(ContextGauge.Level.Normal, ContextGauge.level(0.5f))
        assertEquals(ContextGauge.Level.High, ContextGauge.level(0.75f))
        assertEquals(ContextGauge.Level.Full, ContextGauge.level(0.92f))
    }
}
