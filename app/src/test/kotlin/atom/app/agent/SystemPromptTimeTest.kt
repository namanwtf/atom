package atom.app.agent

import atom.core.llm.ChatMessage
import java.time.ZoneId
import java.time.ZonedDateTime
import kotlin.test.Test
import kotlin.test.assertEquals

/** The time notes on the user's messages read the same from run to run, so a cached prompt keeps matching. */
class SystemPromptTimeTest {
    private val zone = ZoneId.of("Asia/Kolkata")
    private fun at(h: Int, m: Int, day: Int = 21) = ZonedDateTime.of(2026, 12, day, h, m, 0, 0, zone)
    private fun ms(t: ZonedDateTime) = t.toInstant().toEpochMilli()

    @Test
    fun theLatestMessageGetsTheTimeItWasSent() {
        val msgs = listOf(ChatMessage.user("Open Settings"))
        val out = SystemPrompt.withTime(msgs, listOf(ms(at(10, 0))), now = at(10, 1))
        assertEquals("Open Settings\n\n[Current time: 10:00]", out.single().text)
        // Sent long ago (a regenerated reply, a scheduled run): the time now.
        val late = SystemPrompt.withTime(msgs, listOf(ms(at(10, 0))), now = at(11, 30))
        assertEquals("Open Settings\n\n[Current time: 11:30]", late.single().text)
        // Unknown send time: the time now, as before.
        assertEquals("Open Settings\n\n[Current time: 11:30]", SystemPrompt.withTime(msgs, now = at(11, 30)).single().text)
    }

    @Test
    fun anEarlierMessageReadsTheSameInTheNextRun() {
        val first = listOf(ChatMessage.user("Open Settings"))
        val run1 = SystemPrompt.withTime(first, listOf(ms(at(10, 0))), now = at(10, 0))

        val second = first + ChatMessage.assistant("Done.") + ChatMessage.user("Now Wi-Fi")
        val run2 = SystemPrompt.withTime(second, listOf(ms(at(10, 0)), null, ms(at(10, 5))), now = at(10, 5))

        assertEquals(run1[0], run2[0])
        assertEquals("Done.", run2[1].text)
        assertEquals("Now Wi-Fi\n\n[Current time: 10:05]", run2[2].text)
    }

    @Test
    fun anOlderDayShowsItsDateAndNudgesAreLeftAlone() {
        val msgs = listOf(
            ChatMessage.user("Yesterday's request"),
            ChatMessage.user("a note from ATOM").copy(midTurn = true),
            ChatMessage.assistant("ok"),
            ChatMessage.user("Today's request"),
        )
        val out = SystemPrompt.withTime(msgs, listOf(ms(at(22, 15, day = 20)), ms(at(22, 16, day = 20)), null, ms(at(9, 0))), now = at(9, 0))
        assertEquals("Yesterday's request\n\n[Current time: Sunday 20 December 2026, 22:15]", out[0].text)
        assertEquals("a note from ATOM", out[1].text)
        assertEquals("Today's request\n\n[Current time: 09:00]", out[3].text)
    }
}
