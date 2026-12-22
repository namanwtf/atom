package atom.device.screen

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The phone test "a message typed while a task runs": the model read ATOM's own chat, saw the queued "Now reply with
 * just the word QUEUED." in its text field, and typed into it instead of finishing its task.
 */
class OwnScreenTest {
    private val screen = Box(0, 0, 1080, 2400)
    private val own = "io.github.namanwtf.atom"

    private fun composer(text: String?, hint: Boolean = false) = UiNode(
        handle = 1, bounds = Box(40, 2200, 900, 2300), className = "android.widget.EditText", text = text,
        editable = true, focused = true, showingHint = hint,
    )

    private fun root(vararg children: UiNode) = UiNode(handle = 0, bounds = screen, className = "android.widget.FrameLayout", children = children.toList())

    @Test
    fun theQueuedMessageInTheFieldIsNotShown() {
        val queued = "Now reply with just the word QUEUED."
        val title = UiNode(handle = 2, bounds = Box(40, 100, 1000, 160), className = "android.widget.TextView", text = "Wait four times")
        val out = ScreenRenderer.render(listOf(OwnScreen.mask(root(title, composer(queued)))), screen).text
        assertFalse(queued in out, out)
        assertTrue(OwnScreen.QUEUED_MARK in out, out)
        // The rest of the screen is unchanged.
        assertTrue("Wait four times" in out, out)
    }

    @Test
    fun anEmptyFieldAndItsHintStayAsTheyAre() {
        val empty = root(composer(null))
        assertEquals(empty, OwnScreen.mask(empty))
        val hint = root(composer("Message ATOM", hint = true))
        assertEquals(hint, OwnScreen.mask(hint))
    }

    @Test
    fun tapsAndTypingInAtomItselfAreRefusedDuringATask() {
        assertEquals(OwnScreen.NOTE, OwnScreen.refusal(own, own, "Call the wait tool four times, then say done."))
        // Another app in front, or nothing known: allowed.
        assertNull(OwnScreen.refusal("com.android.settings", own, "Turn on Wi-Fi"))
        assertNull(OwnScreen.refusal(null, own, "Turn on Wi-Fi"))
        // A request about ATOM itself may use ATOM's screens.
        assertNull(OwnScreen.refusal(own, own, "Open ATOM's settings and turn on Hey ATOM"))
        assertNull(OwnScreen.refusal("$own.debug", "$own.debug", "change atom's theme to dark"))
    }
}
