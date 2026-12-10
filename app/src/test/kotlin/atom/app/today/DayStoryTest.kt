package atom.app.today

import atom.core.llm.ReasoningEffort
import java.time.LocalDateTime
import java.time.ZoneId
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertNotNull
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class DayStoryTest {
    private val utc = ZoneId.of("UTC")
    private val min = 60_000L
    private val now = LocalDateTime.parse("2026-12-08T10:00").atZone(utc).toInstant().toEpochMilli()

    private fun notice(key: String, ago: Long, pkg: String, app: String, title: String, text: String, category: String? = null) =
        ChatNotice(key, now - ago, pkg, app, title, text, null, category)

    private val notices = listOf(
        notice("a", 5 * min, "com.transsion.oa", "Transsioner", "Approval pending", "Purchase order 4411 needs you"),
        notice("b", 20 * min, "com.slack", "Slack", "Asha", "Can you send the deck before 3?", "msg"),
        notice("c", 30 * min, "com.bank", "Bank", "OTP", "Your code is 482913. Do not share it."),
        notice("d", min, "com.spotify.music", "Spotify", "Playing", "Song", "transport"),
    )

    private fun inputs() = TodayInputs(now, utc, events = emptyList(), notices = notices, calls = emptyList())

    @Test
    fun theInputHasEveryAppButNoNoiseAndNoCodes() {
        val text = DayStory.input(inputs()) { line -> Regex("\\d{6}").find(line)?.value }
        assertTrue("Transsioner · Approval pending: Purchase order 4411 needs you" in text, text)
        assertTrue("Slack · Asha: Can you send the deck before 3?" in text, text)
        assertFalse("Spotify" in text, text)
        assertFalse("482913" in text, text)
        assertTrue(text.indexOf("Transsioner") < text.indexOf("Slack"), "newest first")
    }

    @Test
    fun theReplyBecomesLinesThatOpenTheirApp() {
        val raw = """
            <think>Looking at it.</think>
            1. [Transsioner] Approve purchase order 4411.
            - [Slack] Asha wants the deck before 3pm.
            [Unknown App] Something else
            Not a line
            - [Slack] Asha wants the deck before 3pm.
        """.trimIndent()
        val lines = assertNotNull(DayStory.parse(raw, notices))
        assertEquals(listOf("Transsioner", "Slack", "Unknown App"), lines.map { it.app })
        assertEquals("com.transsion.oa", lines[0].packageName)
        assertEquals(null, lines[2].packageName)
        assertEquals("Approve purchase order 4411.", lines[0].text)
    }

    @Test
    fun nothingMeansAnEmptyStory() {
        assertEquals(emptyList(), DayStory.parse("NOTHING", notices))
        assertEquals(emptyList(), DayStory.parse("Nothing.", notices))
        assertEquals(emptyList(), DayStory.parse("Nothing needs your attention right now.", notices))
    }

    @Test
    fun smallModelFormsAreReadWhenTheAppIsKnown() {
        val raw = """
            Here is what needs you:
            1. **Transsioner**: Approve purchase order 4411.
            - Slack (2) - Asha wants the deck before 3pm.
            * (Calendar) Design review at 12:30.
            Note: this is not an app
        """.trimIndent()
        val lines = assertNotNull(DayStory.parse(raw, notices))
        assertEquals(listOf("Transsioner", "Slack", "Calendar"), lines.map { it.app })
        assertEquals("Approve purchase order 4411.", lines[0].text)
        assertEquals("com.transsion.oa", lines[0].packageName)
        assertEquals("Asha wants the deck before 3pm.", lines[1].text)
    }

    @Test
    fun theTaskFollowsTheDataAndItsExampleIsNotTakenAsALine() {
        val req = DayStory.request("m", "Now: today", null, thinks = false)
        val user = req.messages.last().text
        assertTrue(user.startsWith("Now: today"), user)
        assertTrue("Do not copy the list above" in user, user)
        assertNull(DayStory.parse("[App name] Who wants what, and what I should do.", notices))
    }

    @Test
    fun aReplyWithNoReadableLineIsAFailureNotNothing() {
        assertNull(DayStory.parse("I could not find anything specific to list in a structured way, sorry.", notices))
        assertNull(DayStory.parse("", notices))
        assertNull(DayStory.parse("<think>hmm</think>", notices))
    }

    @Test
    fun atMostFiveLines() {
        val raw = (1..8).joinToString("\n") { "[Slack] item $it" }
        assertEquals(DayStory.MAX_LINES, DayStory.parse(raw, notices)?.size)
    }

    @Test
    fun writtenAgainOnlyWhenSomethingNewCameAndNotTooOften() {
        assertTrue(DayStory.due(now, writtenAt = 0L, basis = 0L, newest = now - min))
        assertFalse(DayStory.due(now, writtenAt = now - 30 * min, basis = now - min, newest = now - min), "nothing new")
        assertFalse(DayStory.due(now, writtenAt = now - 5 * min, basis = now - 10 * min, newest = now - min), "too soon")
        assertTrue(DayStory.due(now, writtenAt = now - 25 * min, basis = now - 30 * min, newest = now - min))
        assertTrue(DayStory.due(now, writtenAt = now - min, basis = now - min, newest = now - min, force = true))
        assertFalse(DayStory.due(now, writtenAt = 0L, basis = 0L, newest = null), "no notifications at all")
    }

    @Test
    fun theRequestLeavesRoomToThinkOnlyWhenTheModelThinks() {
        assertEquals(400, DayStory.request("m", "x", ReasoningEffort.Off, thinks = false).maxOutputTokens)
        assertEquals(1_200, DayStory.request("m", "x", null, thinks = true).maxOutputTokens)
    }
}
