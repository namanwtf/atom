package atom.core

import atom.core.agent.SmallTalk
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** A first message that only greets gets a short prompt and no tools, so the first answer comes fast. */
class SmallTalkTest {
    @Test
    fun greetingsAndThanksAreSmallTalk() {
        listOf(
            "hi", "Hi!", "hello", "Hey ATOM", "hey there", "good morning", "Good morning!", "thanks", "Thank you so much!",
            "hola", "namaste", "नमस्ते", "hi 👋", "what's up", "how are you?", "Hello atom, how are you?", "thx", "ok thanks",
        ).forEach { assertTrue(SmallTalk.matches(it), it) }
    }

    @Test
    fun anythingToDoIsNot() {
        listOf(
            "hi, set an alarm for 7", "hello open settings", "thanks, now turn on wifi", "hi can you call mom",
            "Open the Settings app.", "hey what's the weather", "", "hi hi hi hi hi hi hi hi", "Hello? Is the flashlight on?",
        ).forEach { assertFalse(SmallTalk.matches(it), it) }
    }

    @Test
    fun thePromptIsShortAndDated() {
        val p = SmallTalk.systemPrompt("Friday 1 January 2027")
        assertTrue(p.length < 800, "prompt is ${p.length} chars")
        assertTrue(p.endsWith("Today is Friday 1 January 2027."), p)
    }
}
