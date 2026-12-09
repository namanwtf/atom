package atom.context

import atom.context.notifications.ReplyPick
import atom.context.notifications.ReplyPick.Candidate
import atom.context.notifications.ReplyPick.Pick
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

class ReplyPickTest {
    private val sam = Candidate("k1", "WhatsApp", "Sam Lee", null, 100)
    private val samTg = Candidate("k2", "Telegram", "Sam Lee", null, 90)
    private val family = Candidate("k3", "WhatsApp", "Mum", "Family group", 80)
    private val samah = Candidate("k4", "Messages", "Samah", null, 70)

    @Test
    fun aNameFindsItsChat() {
        assertEquals(family, (ReplyPick.pick("family", null, listOf(sam, family, samah)) as Pick.One).candidate)
        assertEquals(sam, (ReplyPick.pick("Sam Lee", "whatsapp", listOf(sam, samTg, family)) as Pick.One).candidate)
        // "Sam" is a word of "Sam Lee", not of "Samah".
        assertEquals(sam, (ReplyPick.pick("sam", null, listOf(sam, samah)) as Pick.One).candidate)
    }

    @Test
    fun theSameChatInTwoAppsAsksWhich() {
        val many = ReplyPick.pick("Sam", null, listOf(sam, samTg))
        assertIs<Pick.Many>(many)
        assertEquals(listOf(sam, samTg), many.options)
    }

    @Test
    fun severalNotificationsOfOneChatAreOne() {
        val older = sam.copy(key = "k0", postedAt = 50)
        assertEquals(sam, (ReplyPick.pick("Sam", null, listOf(older, sam)) as Pick.One).candidate)
    }

    @Test
    fun nobodyOrNoBlankGuess() {
        assertEquals(Pick.None, ReplyPick.pick("Priya", null, listOf(sam, family)))
        assertEquals(Pick.None, ReplyPick.pick("Sam", "Signal", listOf(sam)))
        assertEquals(sam, (ReplyPick.pick("", null, listOf(sam)) as Pick.One).candidate)
        assertIs<Pick.Many>(ReplyPick.pick("", null, listOf(sam, family)))
    }
}
