package atom.voice

import atom.voice.chat.AudioChatMachine
import atom.voice.chat.AudioChatMachine.Effect
import atom.voice.chat.AudioChatMachine.EndReason
import atom.voice.chat.AudioChatMachine.Event
import atom.voice.chat.AudioChatMachine.State
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

class AudioChatMachineTest {
    private fun handsFree() = AudioChatMachine(handsFree = true, speakAnswers = true)

    @Test
    fun fullHandsFreeLoop() {
        val m = handsFree()
        assertEquals(listOf<Effect>(Effect.Listen(20_000)), m.handle(Event.Start))
        assertEquals(State.Listening, m.state)
        assertEquals(listOf<Effect>(Effect.Send("turn on the flashlight")), m.handle(Event.Heard("  turn on the flashlight ")))
        assertEquals(State.Thinking("turn on the flashlight"), m.state)
        assertEquals(listOf<Effect>(Effect.Speak("Done.")), m.handle(Event.AnswerReady("Done.")))
        assertIs<State.Speaking>(m.state)
        assertEquals(listOf<Effect>(Effect.Listen(20_000)), m.handle(Event.SpeakingDone))
        assertEquals(State.Listening, m.state)
    }

    @Test
    fun silenceEndsTheSessionAfterAboutTwentySeconds() {
        val m = handsFree()
        m.handle(Event.Start)
        assertEquals(listOf<Effect>(Effect.Listen(12_000)), m.handle(Event.NoSpeech(8_000)))
        assertEquals(listOf<Effect>(Effect.Listen(4_000)), m.handle(Event.NoSpeech(8_000)))
        val end = m.handle(Event.NoSpeech(4_000))
        assertEquals(State.Ended(EndReason.Silence), m.state)
        assertTrue(Effect.ReleaseAll in end && Effect.CancelListening in end)
    }

    @Test
    fun speechResetsTheSilenceBudget() {
        val m = handsFree()
        m.handle(Event.Start)
        m.handle(Event.NoSpeech(15_000))
        m.handle(Event.Heard("hello"))
        m.handle(Event.AnswerReady("hi"))
        assertEquals(listOf<Effect>(Effect.Listen(20_000)), m.handle(Event.SpeakingDone))
        assertEquals(0, m.silentMs)
    }

    @Test
    fun bargeInStopsSpeakingAndListens() {
        val m = handsFree()
        m.handle(Event.Start)
        m.handle(Event.Heard("tell me a story"))
        m.handle(Event.AnswerReady("Once upon a time..."))
        assertEquals(listOf(Effect.StopSpeaking, Effect.Listen(20_000)), m.handle(Event.Interrupt))
        assertEquals(State.Listening, m.state)
        // A late "done" from the interrupted answer is ignored.
        assertEquals(emptyList<Effect>(), m.handle(Event.SpeakingDone))
    }

    @Test
    fun tapWhileThinkingStopsTheRun() {
        val m = handsFree()
        m.handle(Event.Start)
        m.handle(Event.Heard("do something long"))
        assertEquals(listOf(Effect.StopRun, Effect.Listen(20_000)), m.handle(Event.Interrupt))
        // The stopped run's answer arriving late is never spoken.
        assertEquals(emptyList<Effect>(), m.handle(Event.AnswerReady("late")))
    }

    @Test
    fun screenOffAndLeaveReleaseEverything() {
        for (event in listOf(Event.ScreenOff, Event.Leave)) {
            val m = handsFree()
            m.handle(Event.Start)
            m.handle(Event.Heard("x"))
            m.handle(Event.AnswerReady("y"))
            val effects = m.handle(event)
            assertEquals(listOf(Effect.CancelListening, Effect.StopSpeaking, Effect.ReleaseAll), effects)
            assertIs<State.Ended>(m.state)
            // Nothing happens after the end.
            assertEquals(emptyList<Effect>(), m.handle(Event.Start))
            assertEquals(emptyList<Effect>(), m.handle(Event.Heard("again")))
        }
    }

    @Test
    fun pushToTalk() {
        val m = AudioChatMachine(handsFree = false, speakAnswers = true)
        assertEquals(emptyList<Effect>(), m.handle(Event.Start)) // waits for the user
        assertEquals(listOf<Effect>(Effect.Listen(null)), m.handle(Event.Press))
        assertEquals(listOf<Effect>(Effect.FinishListening), m.handle(Event.Release))
        m.handle(Event.Heard("what time is it"))
        m.handle(Event.AnswerReady("Noon."))
        assertEquals(emptyList<Effect>(), m.handle(Event.SpeakingDone))
        assertEquals(State.Ready, m.state)
        // Empty turn in push-to-talk just returns to ready, no silence accounting.
        m.handle(Event.Press)
        m.handle(Event.NoSpeech(30_000))
        assertEquals(State.Ready, m.state)
    }

    @Test
    fun pressWhileSpeakingInterruptsInPushToTalk() {
        val m = AudioChatMachine(handsFree = false, speakAnswers = true)
        m.handle(Event.Press)
        m.handle(Event.Heard("q"))
        m.handle(Event.AnswerReady("a"))
        assertEquals(listOf(Effect.StopSpeaking, Effect.Listen(null)), m.handle(Event.Press))
    }

    @Test
    fun answersAreNotSpokenWhenSpeakingIsOff() {
        val m = AudioChatMachine(handsFree = true, speakAnswers = false)
        m.handle(Event.Start)
        m.handle(Event.Heard("q"))
        assertEquals(listOf<Effect>(Effect.Listen(20_000)), m.handle(Event.AnswerReady("a")))
    }

    @Test
    fun errorsReturnToReady() {
        val m = handsFree()
        m.handle(Event.Start)
        assertEquals(listOf<Effect>(Effect.ShowError("Network")), m.handle(Event.RecognitionFailed("Network")))
        assertEquals(State.Ready, m.state)
        assertEquals(listOf<Effect>(Effect.Listen(20_000)), m.handle(Event.Interrupt)) // tap to retry
        m.handle(Event.Heard("q"))
        m.handle(Event.RunFailed("boom"))
        assertEquals(State.Ready, m.state)
    }

    @Test
    fun switchingToPushToTalkCancelsListening() {
        val m = handsFree()
        m.handle(Event.Start)
        assertEquals(listOf<Effect>(Effect.CancelListening), m.handle(Event.ModeChanged(handsFree = false)))
        assertEquals(State.Ready, m.state)
    }

    private fun live() = AudioChatMachine(handsFree = true, speakAnswers = true, listenWhileWorking = true)

    @Test
    fun liveKeepsListeningWhileAtomWorks() {
        val m = live()
        m.handle(Event.Start)
        assertEquals(listOf(Effect.Send("open instagram"), Effect.ListenWhileWorking), m.handle(Event.Heard("open instagram")))
        assertEquals(State.Thinking("open instagram", listening = true), m.state)
        assertTrue(m.listeningWhileWorking)
        // Nothing said: listen again, the work goes on.
        assertEquals(listOf<Effect>(Effect.ListenWhileWorking), m.handle(Event.NoSpeech(5_000)))
        assertEquals(listOf<Effect>(Effect.ListenWhileWorking), m.handle(Event.Heard("  ")))
        // New words join the run under way.
        assertEquals(listOf(Effect.Steer("and open my messages"), Effect.ListenWhileWorking), m.handle(Event.Heard("and open my messages")))
        assertIs<State.Thinking>(m.state)
        // The answer closes the microphone before it is spoken.
        assertEquals(listOf(Effect.CancelListening, Effect.Speak("Done.")), m.handle(Event.AnswerReady("Done.")))
        assertIs<State.Speaking>(m.state)
    }

    @Test
    fun sayingStopWhileAtomWorksStopsTheRunAndListens() {
        val m = live()
        m.handle(Event.Start)
        m.handle(Event.Heard("scroll my feed"))
        val out = m.handle(Event.Heard("Stop!"))
        assertEquals(Effect.StopRun, out.first())
        assertIs<Effect.Listen>(out.last())
        assertEquals(State.Listening, m.state)
    }

    @Test
    fun stopWordsAreOnlyWholeStops() {
        listOf("stop", "Stop it.", "ok stop", "never mind", "cancel that", "forget it", "atom stop now").forEach {
            assertTrue(AudioChatMachine.isStop(it), it)
        }
        listOf("stop the music", "open bus stop app", "cancel my uber ride", "don't stop scrolling").forEach {
            assertTrue(!AudioChatMachine.isStop(it), it)
        }
    }

    @Test
    fun aRecognitionErrorWhileWorkingLeavesTheWorkAlone() {
        val m = live()
        m.handle(Event.Start)
        m.handle(Event.Heard("open settings"))
        assertEquals(emptyList<Effect>(), m.handle(Event.RecognitionFailed("Network")))
        assertEquals(State.Thinking("open settings", listening = false), m.state)
        // The assistant gesture opens the microphone again without stopping the work.
        assertEquals(listOf<Effect>(Effect.ListenNow), m.handle(Event.TalkNow))
        assertTrue(m.listeningWhileWorking)
        // Also while already listening (it may be waiting out a video): listen now.
        assertEquals(listOf<Effect>(Effect.ListenNow), m.handle(Event.TalkNow))
    }

    @Test
    fun wordsThatReachedNoRunStartTheNextTurn() {
        val m = live()
        m.handle(Event.Start)
        m.handle(Event.Heard("open instagram"))
        // The run finished before the words reached it, and its answer is being spoken: the new words win.
        m.handle(Event.AnswerReady("Opened."))
        assertEquals(
            listOf(Effect.StopSpeaking, Effect.Send("open messages"), Effect.ListenWhileWorking),
            m.handle(Event.Said("open messages")),
        )
        assertEquals(State.Thinking("open messages", listening = true), m.state)
        // Still waiting on a run: they replace its answer.
        assertEquals(listOf<Effect>(Effect.Send("the first chat")), m.handle(Event.Said("the first chat")))
    }

    @Test
    fun talkNowStopsTalkingAndListens() {
        val m = live()
        m.handle(Event.Start)
        m.handle(Event.Heard("what's the weather"))
        m.handle(Event.AnswerReady("Sunny."))
        assertEquals(listOf(Effect.StopSpeaking, Effect.Listen(20_000)), m.handle(Event.TalkNow))
        assertEquals(State.Listening, m.state)
    }

    @Test
    fun withoutLiveNothingListensWhileWorking() {
        val m = handsFree()
        m.handle(Event.Start)
        assertEquals(listOf<Effect>(Effect.Send("hi")), m.handle(Event.Heard("hi")))
        assertEquals(emptyList<Effect>(), m.handle(Event.NoSpeech(1_000)))
        assertEquals(listOf<Effect>(Effect.Speak("Hello.")), m.handle(Event.AnswerReady("Hello.")))
    }
}
