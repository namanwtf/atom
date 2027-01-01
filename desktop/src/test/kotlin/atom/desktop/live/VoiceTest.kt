package atom.desktop.live

import atom.desktop.DesktopAi
import atom.linked.SetupProvider
import kotlin.math.PI
import kotlin.math.sin
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class VoiceTest {
    @Test
    fun theChosenAisOwnLiveVoiceComesFirst() {
        val openai = VoicePlan.choose(DesktopAi("openai", "gpt-5", "sk-test"))
        assertEquals(VoiceKind.Realtime("openai"), openai.kind)
        assertEquals("sk-test", openai.realtime?.key)
        val gemini = VoicePlan.choose(DesktopAi("gemini", "gemini-2.5-flash", "AIza-test"))
        assertEquals(VoiceKind.Realtime("gemini"), gemini.kind)
    }

    @Test
    fun withoutALiveVoiceAtomListensWithAKeyTheUserAlreadyHas() {
        val groq = SetupProvider("groq", "Groq", "openai-chat", "https://api.groq.com/openai/v1", "", "llama", "gsk-test")
        val plan = VoicePlan.choose(DesktopAi("anthropic", "some-model", "k-test", others = listOf(groq)))
        assertEquals(VoiceKind.Dictation("groq"), plan.kind)
        assertEquals("gsk-test", plan.dictation?.key)
        // A ChatGPT sign-in is not an API key: no live voice with it, and no speech to text either.
        val signIn = VoicePlan.choose(DesktopAi("openai", "gpt-5", "eyJhbGciOi-signin"))
        assertIs<VoiceKind.TypeOnly>(signIn.kind)
    }

    @Test
    fun withNoKeyForVoiceTypingStillWorks() {
        val offline = VoicePlan.choose(DesktopAi("ollama", "qwen3", ""))
        assertIs<VoiceKind.TypeOnly>(offline.kind)
        assertNull(offline.dictation)
        assertIs<VoiceKind.TypeOnly>(VoicePlan.choose(null).kind)
        // Live voice turned off (no microphone): the same key still listens through speech to text.
        assertEquals(VoiceKind.Dictation("openai"), VoicePlan.choose(DesktopAi("openai", "gpt-5", "sk-test"), realtimeAllowed = false).kind)
    }

    private fun tone(ms: Int, rate: Int, loud: Boolean): ByteArray {
        val n = rate * ms / 1000
        val out = ByteArray(n * 2)
        for (i in 0 until n) {
            val v = if (loud) (sin(2 * PI * 220 * i / rate) * 8000).toInt() else ((i * 7919) % 61) - 30
            out[i * 2] = (v and 0xFF).toByte()
            out[i * 2 + 1] = (v shr 8 and 0xFF).toByte()
        }
        return out
    }

    @Test
    fun speechIsCutIntoUtterancesAtAPause() {
        val rate = 16_000
        val cut = Utterances(rate)
        val got = mutableListOf<ByteArray>()
        repeat(10) { cut.feed(tone(100, rate, loud = false))?.let(got::add) }
        assertTrue(got.isEmpty(), "quiet is not speech")
        repeat(12) { cut.feed(tone(100, rate, loud = true))?.let(got::add) }
        assertTrue(cut.hearing)
        repeat(12) { cut.feed(tone(100, rate, loud = false))?.let(got::add) }
        assertEquals(1, got.size, "one utterance after the pause")
        assertTrue(got[0].size >= rate * 2, "it holds the whole second of speech")
        // A click too short to be words is dropped.
        cut.feed(tone(100, rate, loud = true))
        var short: ByteArray? = null
        repeat(12) { cut.feed(tone(100, rate, loud = false))?.let { short = it } }
        assertNull(short)
    }

    @Test
    fun soundIsWrappedAsWavInMemoryAndResampled() {
        val pcm = tone(500, 16_000, loud = true)
        val wav = Wav.of(pcm, 16_000)
        assertEquals("RIFF", String(wav, 0, 4))
        assertEquals("WAVE", String(wav, 8, 4))
        assertEquals(44 + pcm.size, wav.size)
        val up = Pcm.resample(pcm, 16_000, 48_000)
        assertEquals(pcm.size * 3, up.size)
        val down = Pcm.resample(up, 48_000, 24_000)
        assertNotNull(down)
        assertEquals(pcm.size * 3 / 2, down.size)
    }
}
