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
    fun textsGoThroughSendMessage() {
        for (prompt in listOf(SystemPrompt.FULL, SystemPrompt.COMPACT)) {
            assertTrue("To text someone" in prompt && "send_message" in prompt, prompt)
        }
    }

    @Test
    fun paymentsPostsAndDeletesAreLeftToTheAppsOwnApproval() {
        for (prompt in listOf(SystemPrompt.FULL, SystemPrompt.COMPACT)) {
            assertTrue(Regex("(?i)pay").containsMatchIn(prompt) && Regex("(?i)post").containsMatchIn(prompt) && Regex("(?i)delet").containsMatchIn(prompt), prompt)
            assertTrue("unclear" in prompt, "an unclear recipient or detail still asks")
        }
    }
}
