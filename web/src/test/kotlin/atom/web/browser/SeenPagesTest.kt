package atom.web.browser

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SeenPagesTest {
    @Test
    fun theSamePageReadAgainIsNoticedWhateverTheSpacing() {
        val s = SeenPages()
        assertFalse(s.mark("https://example.com/", "Example Domain\n\nThis domain is for use in examples."))
        assertTrue(s.mark("https://example.com/", "Example Domain This domain   is for use in examples."))
    }

    @Test
    fun anotherPageOrOtherTextIsNew() {
        val s = SeenPages()
        assertFalse(s.mark("https://example.com/", "One"))
        assertFalse(s.mark("https://example.org/", "One"))
        assertFalse(s.mark("https://example.com/", "Two"))
        assertFalse(s.mark("https://example.com/", "   "), "blank text never counts")
        assertFalse(s.mark("https://example.com/", "   "))
    }
}
