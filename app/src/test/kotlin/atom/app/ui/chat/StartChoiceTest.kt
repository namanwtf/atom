package atom.app.ui.chat

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class StartChoiceTest {
    @Test
    fun aFreshInstallWithoutAKeyShowsTheChoiceAndHidesTheChips() {
        val fresh = ModelStatus.NeedsKey("DeepSeek Flash")
        assertTrue(StartChoice.show(fresh, live = false))
        assertFalse(StartChoice.showSuggestions(fresh, live = false))
    }

    @Test
    fun everyNotReadyStateShowsTheChoice() {
        listOf(
            ModelStatus.NotSet,
            ModelStatus.SignIn("OpenAI"),
            ModelStatus.KeyUnreadable("GPT"),
            ModelStatus.NeedsPack("Qwen3"),
        ).forEach { assertTrue(StartChoice.show(it, live = false), it.toString()) }
    }

    @Test
    fun aWorkingModelOrLiveModeGoesStraightToTheChips() {
        assertFalse(StartChoice.show(ModelStatus.Ready("DeepSeek Flash"), live = false))
        assertTrue(StartChoice.showSuggestions(ModelStatus.Ready("DeepSeek Flash"), live = false))
        assertFalse(StartChoice.show(ModelStatus.NotSet, live = true))
    }
}
