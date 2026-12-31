package atom.desktop

import atom.core.io.deleteTreeNoFollow
import atom.linked.LinkSetup
import atom.linked.SetupProvider
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class DesktopAiTest {
    private val home = Files.createTempDirectory("atom-ai").toFile()

    @AfterTest
    fun cleanUp() {
        home.deleteTreeNoFollow()
    }

    private val deepseek = SetupProvider("deepseek", "DeepSeek", "OpenAiChat", "https://api.deepseek.com/v1", "deepseek", "deepseek-chat", "sk-1")
    private val ownProxy = SetupProvider("my-proxy", "My proxy", "OpenAiChat", "https://llm.example.org/v1", "openai", "gpt-x", "sk-2")

    @Test
    fun thePhonesChosenAiBecomesThisComputersAi() {
        val applied = DesktopAi.applySetup(home, "Pixel", LinkSetup(chosen = deepseek, others = listOf(ownProxy)))
        val ai = assertNotNull(applied.ai)
        assertEquals("Set up from Pixel: DeepSeek, deepseek-chat.", applied.note)
        assertEquals(ai, DesktopAi.load(home))
        assertEquals("Pixel", ai.fromPhone)
        assertEquals(listOf("my-proxy"), ai.others.map { it.id })
        assertTrue(!ai.toString().contains("sk-"), ai.toString())
        ai.engine()
    }

    @Test
    fun aProviderThePhoneAddedByHandWorksHereToo() {
        val ai = assertNotNull(DesktopAi.applySetup(home, "Pixel", LinkSetup(chosen = ownProxy)).ai)
        assertEquals("My proxy", ai.label)
        ai.engine()
    }

    @Test
    fun aPhoneOnItsOfflineModelLendsItsOtherKey() {
        val applied = DesktopAi.applySetup(home, "Pixel", LinkSetup(others = listOf(deepseek), offlineModel = "Qwen3 1.7B"))
        assertEquals("deepseek", applied.ai?.provider)
        assertTrue(applied.note.contains("offline model (Qwen3 1.7B)"), applied.note)
    }

    @Test
    fun nothingToCopySaysSoAndSavesNothing() {
        val applied = DesktopAi.applySetup(home, "Pixel", LinkSetup(offlineModel = "Qwen3 1.7B"))
        assertNull(applied.ai)
        assertNull(DesktopAi.load(home))
        assertTrue(applied.note.contains("AI button"), applied.note)
    }
}
