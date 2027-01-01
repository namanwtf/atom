package atom.desktop.live

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

class LiveSafetyTest {
    @Test
    fun payingDeletingAndPostingAskFirst() {
        assertIs<Verdict.Ask>(LiveSafety.click("Pay now", null, null, "buy the red shoes"))
        assertIs<Verdict.Ask>(LiveSafety.click("Place order", null, null, "buy the red shoes"))
        assertIs<Verdict.Ask>(LiveSafety.click("Delete", null, null, "tidy my desktop"))
        assertIs<Verdict.Ask>(LiveSafety.click("Post", null, null, "write a tweet"))
        // The screen's own label counts too, even when the model called it something else.
        assertIs<Verdict.Ask>(LiveSafety.click("the blue button", "Buy now", null, "look at shoes"))
        assertEquals(Verdict.Go, LiveSafety.click("Search", null, null, "find shoes"))
    }

    @Test
    fun sendingAsksUnlessTheUserNamedWhoItGoesTo() {
        assertIs<Verdict.Ask>(LiveSafety.click("Send", null, null, "write to my boss"))
        assertIs<Verdict.Ask>(LiveSafety.click("Send", null, "Mallory", "email Priya the report"))
        assertEquals(Verdict.Go, LiveSafety.click("Send", null, "Priya", "email Priya the report"))
    }

    @Test
    fun aClickNeedsTheWordsOnTheControl() {
        assertIs<Verdict.Refuse>(LiveSafety.click(null, null, null, "anything"))
        assertIs<Verdict.Refuse>(LiveSafety.click("  ", "", null, "anything"))
    }

    @Test
    fun keysThatEraseOrCloseAsk() {
        assertIs<Verdict.Ask>(LiveSafety.key("cmd+backspace", "clean up"))
        assertIs<Verdict.Ask>(LiveSafety.key("shift+delete", "clean up"))
        assertIs<Verdict.Ask>(LiveSafety.key("alt+f4", "open the notes"))
        assertEquals(Verdict.Go, LiveSafety.key("alt+f4", "close this window"))
        assertIs<Verdict.Ask>(LiveSafety.key("cmd+q", "open the notes"))
        assertEquals(Verdict.Go, LiveSafety.key("cmd+q", "quit Safari"))
        assertEquals(Verdict.Go, LiveSafety.key("backspace", "fix the typo"))
        assertEquals(Verdict.Go, LiveSafety.key("ctrl+t", "new tab"))
    }

    @Test
    fun passwordsAndCardNumbersOnlyWhenTheUserSaidThem() {
        assertIs<Verdict.Refuse>(LiveSafety.type("hunter2", secureField = true, userWords = "log me in"))
        assertEquals(Verdict.Go, LiveSafety.type("hunter2", secureField = true, userWords = "log in, the password is hunter2"))
        assertIs<Verdict.Refuse>(LiveSafety.type("4111 1111 1111 1111", secureField = false, userWords = "buy it"))
        assertEquals(Verdict.Go, LiveSafety.type("4111 1111 1111 1111", secureField = false, userWords = "my card is 4111 1111 1111 1111"))
        assertEquals(Verdict.Go, LiveSafety.type("apple.com", secureField = false, userWords = "go to apple"))
    }

    @Test
    fun atomNeverClicksItsOwnBar() {
        val own = listOf(intArrayOf(500, 700, 468, 200))
        assertIs<Verdict.Refuse>(LiveSafety.onOwnWindow(600, 750, own))
        assertEquals(Verdict.Go, LiveSafety.onOwnWindow(100, 100, own))
        assertEquals(Verdict.Go, LiveSafety.onOwnWindow(968, 750, own))
    }
}
