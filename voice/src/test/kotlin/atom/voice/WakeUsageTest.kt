package atom.voice

import kotlin.test.Test
import kotlin.test.assertEquals

class WakeUsageTest {
    @Test
    fun aDayAddsUpAndANewDayStartsAtZero() {
        val d = WakeDay("2026-12-19", 0, 0).plus("2026-12-19", 60_000, 120).plus("2026-12-19", 30_000, 80)
        assertEquals(WakeDay("2026-12-19", 90_000, 200), d)
        assertEquals(WakeDay("2026-12-20", 1_000, 5), d.plus("2026-12-20", 1_000, 5))
        assertEquals(WakeDay("2026-12-20", 0, 0), d.on("2026-12-20"))
        assertEquals(d, d.on("2026-12-19"))
        assertEquals(d, d.plus("2026-12-19", -5, -5)) // a clock going back adds nothing
    }

    @Test
    fun durationsReadPlainly() {
        assertEquals("under a minute", WakeUsage.duration(59_000))
        assertEquals("12 min", WakeUsage.duration(12 * 60_000L))
        assertEquals("2 h", WakeUsage.duration(120 * 60_000L))
        assertEquals("2 h 5 min", WakeUsage.duration(125 * 60_000L))
        assertEquals("under a second", WakeUsage.cpu(400))
        assertEquals("8 s", WakeUsage.cpu(8_400))
        assertEquals("2 min 5 s", WakeUsage.cpu(125_000))
    }
}
