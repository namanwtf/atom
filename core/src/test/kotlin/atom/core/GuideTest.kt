package atom.core

import atom.core.agent.ToolGate
import atom.core.agent.RunTrust
import atom.core.agent.Taint
import atom.core.guide.GuideBox
import atom.core.guide.GuideCheck
import atom.core.guide.GuideEnd
import atom.core.guide.GuideEvent
import atom.core.guide.GuideGate
import atom.core.guide.GuideIntent
import atom.core.guide.GuideRun
import atom.core.llm.ToolSpec
import atom.core.tool.Risk
import atom.core.tool.Tool
import atom.core.tool.ToolContext
import atom.core.tool.ToolResult
import atom.core.tool.schema
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** "Show me how": which words guide and which act, when a step is done, and that the mode is enforced in code. */
class GuideTest {
    @Test
    fun askingToBeShownGuides() {
        listOf(
            "Show me how to turn on dark mode",
            "show me where the wallpaper setting is",
            "Where do I change my wallpaper?",
            "where can I find Bluetooth",
            "Teach me how to take a screenshot",
            "walk me through setting up a hotspot",
            "can you show me?",
            "Just show me.",
            "show me instead please",
        ).forEach { assertTrue(GuideIntent.wantsGuide(it), it) }
        // Not a request to be shown: something to show or do.
        listOf("Show me my photos", "show me the weather", "turn on dark mode", "open settings", "hi", "")
            .forEach { assertFalse(GuideIntent.wantsGuide(it), it) }
    }

    @Test
    fun aHowToQuestionGuidesWhenSpokenAndOffersShowMeInChat() {
        val q = "How do I turn on dark mode?"
        assertFalse(GuideIntent.wantsGuide(q))
        assertTrue(GuideIntent.wantsGuide(q, spoken = true))
        assertTrue(GuideIntent.isHowTo(q))
        assertTrue(GuideIntent.isHowTo("ok so how can I turn off vibration"))
        assertTrue(GuideIntent.isHowTo("Where is the Wi-Fi setting?"))
        assertFalse(GuideIntent.isHowTo("What is the capital of France?"))
        assertFalse(GuideIntent.isHowTo("Turn on dark mode"))
        // The chip's own request guides.
        assertTrue(GuideIntent.wantsGuide(GuideIntent.SHOW_ME_REQUEST))
    }

    @Test
    fun justDoItActs() {
        listOf("Just do it", "ok, do it for me", "you do it", "do it yourself please", "Fine, do it.", "take over", "just do it for me")
            .forEach {
                assertTrue(GuideIntent.wantsAct(it), it)
                assertFalse(GuideIntent.wantsGuide(it, spoken = true), it)
                assertFalse(GuideIntent.guideFor(it, spoken = true, guiding = true), it)
            }
        assertFalse(GuideIntent.wantsAct("show me how to do it"))
    }

    @Test
    fun aFollowUpKeepsTheGuideAndANewRequestEndsIt() {
        listOf("ok", "next", "done", "I did it", "what now?", "ok next", "I can't find it", "")
            .forEach {
                assertTrue(GuideIntent.guideFor(it, spoken = false, guiding = true), it)
                assertFalse(GuideIntent.guideFor(it, spoken = false, guiding = false), it)
            }
        // Something new to do is done by ATOM, as usual.
        assertFalse(GuideIntent.guideFor("turn on wifi", spoken = true, guiding = true))
        assertFalse(GuideIntent.guideFor("send hi to mom on WhatsApp", spoken = false, guiding = true))
    }

    @Test
    fun inLiveTheNewestUtteranceDecides() {
        var on = GuideIntent.modeAfter("hello\nshow me how to turn on dark mode", guiding = false)
        assertTrue(on)
        on = GuideIntent.modeAfter("hello\nshow me how to turn on dark mode\nok", guiding = on)
        assertTrue(on)
        on = GuideIntent.modeAfter("hello\nshow me how to turn on dark mode\nok\njust do it", guiding = on)
        assertFalse(on)
        // The same words again (ATOM's own turn ended in between) do not change anything.
        assertFalse(GuideIntent.modeAfter("hello\nshow me how to turn on dark mode\nok\njust do it\n", guiding = false))
        // Nothing heard yet: the mode stays.
        assertTrue(GuideIntent.modeAfter("", guiding = true))
    }

    private val display = GuideCheck.Target(GuideBox(60, 900, 1020, 1040), "Display", "com.android.settings", "Settings")
    private val screen = GuideBox(0, 0, 1080, 2400)

    @Test
    fun aTapOnTheRingedElementFinishesTheStep() {
        // The element itself.
        assertEquals(GuideEnd.Tapped, GuideCheck.done(display, GuideEvent.Click(GuideBox(80, 920, 1000, 1020), "Display", "com.android.settings"), screen))
        // The row around its title (settings report the whole row).
        val title = display.copy(box = GuideBox(200, 940, 420, 990))
        assertEquals(GuideEnd.Tapped, GuideCheck.done(title, GuideEvent.Click(GuideBox(0, 900, 1080, 1040), null, "com.android.settings"), screen))
        // A finger just outside the thin ring still counts.
        assertEquals(GuideEnd.Tapped, GuideCheck.done(display, GuideEvent.Click(GuideBox(0, 1040, 1080, 1070), null, null), screen))
        // No place given: its text.
        assertEquals(GuideEnd.Tapped, GuideCheck.done(display, GuideEvent.Click(null, "Display", null), screen))
    }

    @Test
    fun aTapElsewhereDoesNotCount() {
        assertNull(GuideCheck.done(display, GuideEvent.Click(GuideBox(60, 1200, 1020, 1340), "Battery", "com.android.settings"), screen))
        // A page-sized view the app reports for any tap.
        assertNull(GuideCheck.done(display, GuideEvent.Click(screen, null, "com.android.settings"), screen))
        // Another app's tap.
        assertNull(GuideCheck.done(display, GuideEvent.Click(GuideBox(80, 920, 1000, 1020), "Display", "com.other"), screen))
        // Scrolling the list is not the step.
        assertNull(GuideCheck.done(display, GuideEvent.Scrolled("com.android.settings"), screen))
        assertNull(GuideCheck.done(display, GuideEvent.Click(null, "Sound", null), screen))
    }

    @Test
    fun theNextScreenFinishesTheStep() {
        // The page the element opens.
        assertEquals(GuideEnd.Moved, GuideCheck.done(display, GuideEvent.Window("com.android.settings", "Display"), screen))
        // Another page than the one the step started on.
        assertEquals(GuideEnd.Moved, GuideCheck.done(display, GuideEvent.Window("com.android.settings", "Display & touch"), screen))
        // Another app.
        assertEquals(GuideEnd.Moved, GuideCheck.done(display, GuideEvent.Window("com.google.android.apps.nexuslauncher", null), screen))
        // The same page again (a redraw) does not count, nor a window event that names nothing.
        assertNull(GuideCheck.done(display, GuideEvent.Window("com.android.settings", "Settings"), screen))
        assertNull(GuideCheck.done(display, GuideEvent.Window("com.android.settings", null), screen))
        assertNull(GuideCheck.done(display.copy(title = null), GuideEvent.Window("com.android.settings", "Network"), screen))
    }

    @Test
    fun aStepWithNoElementIsDoneByAnyMove() {
        val scroll = GuideCheck.Target(null, null, "com.android.settings")
        assertEquals(GuideEnd.Moved, GuideCheck.done(scroll, GuideEvent.Scrolled("com.android.settings"), screen))
        assertEquals(GuideEnd.Tapped, GuideCheck.done(scroll, GuideEvent.Click(null, null, null), screen))
    }

    @Test
    fun stepsFollowOneAnotherAndTheModelHearsWhatHappened() {
        // A guide of three steps: each result numbers its step and says what comes next.
        val texts = listOf(
            GuideCheck.resultText(GuideEnd.Tapped, 1, "Display", "app: com.android.settings\nn3 Dark theme", 90),
            GuideCheck.resultText(GuideEnd.Moved, 2, "Dark theme", "n1 Use dark theme", 90),
            GuideCheck.resultText(GuideEnd.Tapped, 3, "Use dark theme", "n1 Use dark theme, checked", 90),
        )
        texts.forEachIndexed { i, t -> assertTrue(t.startsWith("Step ${i + 1} done"), t) }
        assertTrue("guide_step" in texts[0] && "n3 Dark theme" in texts[0], texts[0])
        val stopped = GuideCheck.resultText(GuideEnd.Interrupted, 2, "Dark theme", null, 90, said = "just do it")
        assertTrue("stopped" in stopped && "just do it" in stopped && "yourself" in stopped, stopped)
        val late = GuideCheck.resultText(GuideEnd.TimedOut, 1, "Display", null, 60)
        assertTrue("60 s" in late && "Display" in late, late)
    }

    private class Fake(name: String, override val risk: Risk, val runs: MutableList<String>) : Tool {
        override val spec = ToolSpec(name, "Does $name.", schema { string("id", "i") })
        override suspend fun run(args: JsonObject, ctx: ToolContext): ToolResult {
            runs += spec.name
            return ToolResult.ok("ran")
        }
    }

    private val ctx = object : ToolContext {
        override val taskId = "t"
        var asked = 0
        override suspend fun confirm(action: String): Boolean {
            asked++
            return true
        }
    }

    @Test
    fun inShowMeModeOnlyLookingAndPointingRun() = runTest {
        val runs = mutableListOf<String>()
        val tap = Fake("tap", Risk.Act, runs)
        val dark = Fake("set_dark_mode", Risk.Act, runs)
        val shell = Fake("shell", Risk.Sensitive, runs)
        val read = Fake("read_screen", Risk.Read, runs)
        val guide = Fake(GuideGate.TOOL, Risk.Read, runs)
        val open = Fake("open_app", Risk.Act, runs)
        val trust = RunTrust({ "show me how to turn on dark mode" }, Taint())
        val mode = GuideRun(on = true)
        withContext(mode) {
            for (t in listOf(tap, dark, shell)) {
                val r = assertNotNull(ToolGate.admit(t.spec.name, t, JsonObject(emptyMap()), ctx, trust) { t.spec.name }, t.spec.name)
                assertTrue(r.isError && r.text == GuideGate.REFUSAL, r.text)
            }
            for (t in listOf(read, guide, open)) assertNull(ToolGate.admit(t.spec.name, t, JsonObject(emptyMap()), ctx, trust) { t.spec.name }, t.spec.name)
            // Nothing was asked for a step that was never going to run (the shell would have asked first).
            assertEquals(0, ctx.asked)
            // "Just do it": the same run acts again.
            mode.on = false
            assertNull(ToolGate.admit("tap", tap, JsonObject(emptyMap()), ctx, trust) { "tap" })
        }
        // Outside show-me mode nothing changes.
        assertNull(ToolGate.admit("tap", tap, JsonObject(emptyMap()), ctx, trust) { "tap" })
    }
}
