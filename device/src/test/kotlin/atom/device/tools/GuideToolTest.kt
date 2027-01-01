package atom.device.tools

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** A show-me step given without an id still rings the element it names, when that is a plain tap. */
class GuideToolTest {
    @Test
    fun theElementAStepNamesIsRead() {
        assertEquals("Dark mode", GuideTool.named("Tap Dark mode"))
        assertEquals("Display", GuideTool.named("Now tap on Display."))
        assertEquals("Dark theme", GuideTool.named("Tap the Dark theme switch"))
        assertEquals("Network & internet", GuideTool.named("Press \"Network & internet\""))
        // Not a plain tap: nothing to find by name.
        assertNull(GuideTool.named("Scroll down a little"))
        assertNull(GuideTool.named("Look for the gear icon near the top right of the screen"))
        assertNull(GuideTool.named("Tap"))
    }

    @Test
    fun aScrollStepRingsNothing() {
        assertTrue(GuideTool.isScroll("Scroll down a little"))
        assertTrue(GuideTool.isScroll("Now swipe up"))
        assertFalse(GuideTool.isScroll("Tap Scroll lock"))
    }
}
