package atom.voice.live

import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class LiveIdleTest {
    private val q = LiveIdle.QUIET_MS

    @Test
    fun aSessionNobodyUsesEndsAfterTheQuietTime() = runTest {
        val states = MutableStateFlow<LiveState>(LiveState.On(endsAt = 0))
        val quiet = async { LiveIdle.awaitQuiet(states) }
        advanceTimeBy(q - 1_000); runCurrent()
        assertFalse(quiet.isCompleted)
        advanceTimeBy(2_000); runCurrent()
        assertTrue(quiet.isCompleted)
    }

    @Test
    fun wordsStartTheQuietTimeAgain() = runTest {
        val states = MutableStateFlow<LiveState>(LiveState.On(endsAt = 0))
        val quiet = async { LiveIdle.awaitQuiet(states) }
        advanceTimeBy(q - 1_000); runCurrent()
        states.value = LiveState.On(endsAt = 0, heard = "open settings")
        advanceTimeBy(q - 1_000); runCurrent()
        assertFalse(quiet.isCompleted)
        advanceTimeBy(2_000); runCurrent()
        assertTrue(quiet.isCompleted)
    }

    @Test
    fun aPhoneActionOrSpeakingKeepsItOn() = runTest {
        val states = MutableStateFlow<LiveState>(LiveState.On(endsAt = 0, doing = "tap"))
        val quiet = async { LiveIdle.awaitQuiet(states) }
        advanceTimeBy(3 * q); runCurrent()
        assertFalse(quiet.isCompleted)
        states.value = LiveState.On(endsAt = 0, speaking = true)
        advanceTimeBy(3 * q); runCurrent()
        assertFalse(quiet.isCompleted)
        states.value = LiveState.On(endsAt = 0)
        advanceTimeBy(q + 1_000); runCurrent()
        assertTrue(quiet.isCompleted)
    }

    @Test
    fun theMicrophoneLevelAloneIsNotActivity() = runTest {
        val states = MutableStateFlow<LiveState>(LiveState.On(endsAt = 0))
        val quiet = async { LiveIdle.awaitQuiet(states) }
        repeat(10) { i ->
            advanceTimeBy(q / 10); runCurrent()
            states.value = LiveState.On(endsAt = 0, level = (i % 3) / 3f)
        }
        advanceTimeBy(1_000); runCurrent()
        assertTrue(quiet.isCompleted)
    }

    @Test
    fun notWhileConnecting() = runTest {
        val states = MutableStateFlow<LiveState>(LiveState.Connecting)
        val quiet = async { LiveIdle.awaitQuiet(states) }
        advanceTimeBy(3 * q); runCurrent()
        assertFalse(quiet.isCompleted)
        quiet.cancel()
    }
}
