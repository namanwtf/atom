package atom.voice

import atom.voice.live.Live
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class LiveCommandTest {
    @Test
    fun startWordsOpenLive() {
        listOf(
            "Go live", "go live.", "Start Live", "start live mode", "Live mode", "Live", "Hey ATOM, go live",
            "Let's go live!", "open Live please", "turn on live mode", "ATOM Live", "switch to live", "start a live session",
        ).forEach { assertTrue(Live.isStartCommand(it), it) }
    }

    @Test
    fun otherSentencesGoToTheModel() {
        listOf(
            "", "I live in Delhi", "go live on Instagram", "what is live mode", "deliver it", "is the match live",
            "open YouTube live", "stop live",
        ).forEach { assertFalse(Live.isStartCommand(it), it) }
    }
}
