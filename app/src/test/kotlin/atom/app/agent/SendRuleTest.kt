package atom.app.agent

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** A message the user asked to send goes out without a second "shall I send it?"; money, posts and deletes still ask. */
class SendRuleTest {
    @Test
    fun requestedMessagesAreSentWithoutAskingAgain() {
        for (prompt in listOf(SystemPrompt.FULL, SystemPrompt.COMPACT)) {
            assertFalse("before sending any message" in prompt, prompt)
            assertFalse("sending messages, or deleting" in prompt, prompt)
            assertTrue(Regex("send it[,:]? (do not|never) ask", RegexOption.IGNORE_CASE).containsMatchIn(prompt.replace("\n", " ")) ||
                "never ask \"shall I send it?\"" in prompt, prompt)
        }
    }

    @Test
    fun paymentsPostsAndDeletesStillAsk() {
        for (prompt in listOf(SystemPrompt.FULL, SystemPrompt.COMPACT)) {
            assertTrue("purchases" in prompt && "public posts" in prompt && "delet" in prompt, prompt)
            assertTrue("unclear" in prompt, "an unclear recipient still asks")
        }
    }
}
