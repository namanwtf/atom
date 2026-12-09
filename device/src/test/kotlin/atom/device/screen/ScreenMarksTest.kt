package atom.device.screen

import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** What a marked screenshot draws: the read's elements as boxes with their ids, and a grid in round screen pixels. */
class ScreenMarksTest {
    @AfterTest
    fun clear() = TapTargets.clear()

    @Test
    fun drawsTheElementsButNotContainersTinyOrOffScreenOnes() {
        val plan = ScreenMarks.plan(
            mapOf(
                "n1" to Box(0, 0, 1080, 2400), // the whole window
                "n3" to Box(40, 2100, 1040, 2260), // a button
                "n2" to Box(60, 300, 1020, 420), // a row
                "n4" to Box(500, 500, 504, 504), // too small to label
                "n5" to Box(0, 2500, 200, 2600), // below the screen
                "n6" to Box(1000, 100, 1200, 200), // partly off the right edge: clamped
            ),
            1080,
            2400,
        )
        assertEquals(listOf("n2", "n3", "n6"), plan.marks.map { it.id })
        assertEquals(Box(1000, 100, 1080, 200), plan.marks.last().box)
    }

    @Test
    fun keepsTheSmallestWhenThereAreTooMany() {
        val boxes = (1..100).associate { i -> "n$i" to Box(0, i * 20, 10 + i * 5, i * 20 + 15) }
        val plan = ScreenMarks.plan(boxes, 1080, 2400)
        assertEquals(ScreenMarks.MAX_MARKS, plan.marks.size)
        assertEquals("n1", plan.marks.first().id)
        assertEquals("n${ScreenMarks.MAX_MARKS}", plan.marks.last().id)
    }

    @Test
    fun gridStepIsRoundAndNearASixthOfTheWidth() {
        assertEquals(200, ScreenMarks.gridStep(1080))
        assertEquals(250, ScreenMarks.gridStep(1440))
        assertEquals(100, ScreenMarks.gridStep(720))
    }

    @Test
    fun theNoteSaysHowToTap() {
        val withMarks = ScreenMarks.note(ScreenMarks.plan(mapOf("n2" to Box(60, 300, 1020, 420)), 1080, 2400))
        assertTrue("tap those by id" in withMarks && "every 200 px" in withMarks)
        val gridOnly = ScreenMarks.note(ScreenMarks.plan(emptyMap(), 1080, 2400))
        assertTrue("tap those by id" !in gridOnly && "screen pixels" in gridOnly)
    }

    @Test
    fun aReadRemembersEveryElementForTheMarksLabelledOrNot() {
        TapTargets.remember(mapOf("n1" to Box(0, 0, 100, 100), "n2" to Box(0, 0, 0, 0), "n3" to Box(10, 10, 50, 50)), mapOf("n1" to "OK"), "app")
        assertEquals(setOf("n1", "n3"), TapTargets.boxes.keys)
        TapTargets.clear()
        assertTrue(TapTargets.boxes.isEmpty())
    }
}
