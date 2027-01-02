package atom.desktop

import atom.core.io.deleteTreeNoFollow
import atom.desktop.live.LiveProblem
import atom.desktop.live.VoiceKey
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.io.File
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ChatVoiceTest {
    private val dir: File = Files.createTempDirectory("atom-voice-test").toFile()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    @AfterTest
    fun cleanUp() {
        scope.cancel()
        dir.deleteTreeNoFollow()
    }

    private val openAi = DesktopAi("openai", "gpt-4.1", "sk-test")

    /** 100 ms of sound at 16 kHz: a loud voice-like tone, or silence. */
    private fun chunk(loud: Boolean) = ByteArray(ChatVoice.RATE / 10 * 2).also { b ->
        if (loud) for (i in 0 until b.size / 2) {
            val v = if (i % 2 == 0) 8000 else -8000
            b[i * 2] = (v and 0xFF).toByte()
            b[i * 2 + 1] = (v shr 8).toByte()
        }
    }

    /** A microphone that plays [loud] chunks of voice, then silence; with [forever], the voice never stops. */
    private class FakeMic(private val loud: Int, private val quiet: Int = 1_000, private val forever: Boolean = false, private val make: (Boolean) -> ByteArray) : SoundIn {
        val reads = AtomicInteger()
        val closed = AtomicBoolean()
        override fun read(ms: Int): ByteArray {
            val n = reads.getAndIncrement()
            if (forever) {
                Thread.sleep(2)
                return make(true)
            }
            return when {
                n < loud -> make(true)
                n < loud + quiet -> make(false)
                else -> ByteArray(0)
            }
        }
        override fun close() = closed.set(true)
    }

    private class Outcome {
        val words = CompletableDeferred<String>()
        val note = CompletableDeferred<String>()
    }

    private fun ChatVoice.start(ai: DesktopAi?, out: Outcome) = toggle(ai, { out.words.complete(it) }, { out.note.complete(it) })

    @Test
    fun spokenWordsComeBackForTheBoxAfterAPause() = runBlocking {
        val mic = FakeMic(loud = 8) { chunk(it) }
        var asked: Pair<VoiceKey, Int>? = null
        val voice = ChatVoice(scope, openMic = { mic }, dictate = { k, pcm, _ -> asked = k to pcm.size; "turn on do not disturb" }, micProblem = { null }, pauseMs = 500)
        val out = Outcome()
        voice.start(openAi, out)
        assertEquals(ChatVoice.Phase.Listening, voice.state.value.phase)
        assertEquals("turn on do not disturb", withTimeout(5_000) { out.words.await() })
        assertEquals("openai", asked?.first?.provider, "the chosen AI's own key is used")
        assertTrue((asked?.second ?: 0) >= 8 * ChatVoice.RATE / 10 * 2, "the spoken part is sent")
        waitFor { voice.state.value.phase == ChatVoice.Phase.Idle }
        assertTrue(mic.closed.get(), "the microphone is let go")
        assertTrue(mic.reads.get() < 40, "a pause ends listening on its own (${mic.reads.get()} reads)")
        assertFalse(out.note.isCompleted)
    }

    @Test
    fun aSecondTapStopsAndTheWordsSoFarAreWrittenDown() = runBlocking {
        val mic = FakeMic(loud = 0, forever = true) { chunk(it) }
        val voice = ChatVoice(scope, openMic = { mic }, dictate = { _, _, _ -> "hello there" }, micProblem = { null })
        val out = Outcome()
        voice.start(openAi, out)
        waitFor { voice.state.value.hearing }
        voice.start(openAi, out)
        assertEquals("hello there", withTimeout(5_000) { out.words.await() })
        assertTrue(mic.closed.get())
    }

    @Test
    fun withoutAKeyForSpeechItSaysSoAndNeverOpensTheMicrophone() = runBlocking {
        val opened = AtomicBoolean()
        val voice = ChatVoice(scope, openMic = { opened.set(true); FakeMic(1) { chunk(it) } }, dictate = { _, _, _ -> "x" }, micProblem = { null })
        val out = Outcome()
        voice.start(DesktopAi("deepseek", "deepseek-chat", "k"), out)
        assertEquals(ChatVoice.NO_KEY, out.note.await())
        val none = Outcome()
        voice.start(null, none)
        assertEquals(ChatVoice.NO_AI, none.note.await())
        assertFalse(opened.get())
        assertEquals(ChatVoice.Phase.Idle, voice.state.value.phase)
    }

    @Test
    fun aMicrophoneTheSystemBlocksIsExplainedInPlainWords() = runBlocking {
        val problem = LiveProblem("ATOM can't hear you yet.", "Turn on ATOM in Privacy & Security › Microphone.", null)
        val voice = ChatVoice(scope, openMic = { error("should not open") }, dictate = { _, _, _ -> "x" }, micProblem = { problem })
        val out = Outcome()
        voice.start(openAi, out)
        assertEquals("ATOM can't hear you yet. Turn on ATOM in Privacy & Security › Microphone.", out.note.await())

        val broken = ChatVoice(scope, openMic = { error("no microphone") }, dictate = { _, _, _ -> "x" }, micProblem = { null })
        val out2 = Outcome()
        broken.start(openAi, out2)
        assertEquals(ChatVoice.NO_MIC, withTimeout(5_000) { out2.note.await() })
        waitFor { broken.state.value.phase == ChatVoice.Phase.Idle }
    }

    @Test
    fun silenceOrNoWordsBackGiveANoteNotAnEmptyMessage() = runBlocking {
        val quiet = ChatVoice(scope, openMic = { FakeMic(loud = 0, quiet = 5) { chunk(it) } }, dictate = { _, _, _ -> "x" }, micProblem = { null })
        val out = Outcome()
        quiet.start(openAi, out)
        assertEquals(ChatVoice.NOTHING_HEARD, withTimeout(5_000) { out.note.await() })

        val blank = ChatVoice(scope, openMic = { FakeMic(loud = 8) { chunk(it) } }, dictate = { _, _, _ -> "  " }, micProblem = { null }, pauseMs = 500)
        val out2 = Outcome()
        blank.start(openAi, out2)
        assertEquals(ChatVoice.NOT_CAUGHT, withTimeout(5_000) { out2.note.await() })
        assertFalse(out2.words.isCompleted)
    }

    @Test
    fun theWindowPutsSpokenWordsInTheBoxWithoutSendingThem() = runBlocking {
        val home = File(dir, "pc")
        val book = PhoneBook(File(home, "phones.json"))
        val hub = Hub(DesktopKey.load(home), book, "Desk", 0)
        val sent = AtomicInteger()
        try {
            val voice = ChatVoice(scope, openMic = { FakeMic(loud = 8) { chunk(it) } }, dictate = { _, _, _ -> "what's on my calendar" }, micProblem = { null }, pauseMs = 500)
            val model = WindowModel(home, book, hub, scope, voice = voice) { _, _, _ -> WindowModel.Chat { _, _, _ -> sent.incrementAndGet(); "ok" } }
            assertEquals(null, model.saveAi("openai", "gpt-4.1", "sk-test"))
            model.speak()
            waitFor { model.state.value.spoken != null }
            assertEquals("what's on my calendar", model.state.value.spoken)
            model.spokenTaken()
            assertEquals(null, model.state.value.spoken)
            assertEquals(0, sent.get(), "speaking fills the box; only Enter sends")
        } finally {
            hub.stop()
        }
    }

    private suspend fun waitFor(cond: () -> Boolean) = withTimeout(5_000) {
        while (!cond()) kotlinx.coroutines.delay(20)
    }
}
