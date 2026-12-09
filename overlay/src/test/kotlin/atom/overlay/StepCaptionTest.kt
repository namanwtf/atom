package atom.overlay

import atom.overlay.run.StepCaption
import atom.ui.feature.HostStep
import atom.ui.feature.StepState
import kotlin.test.Test
import kotlin.test.assertEquals

class StepCaptionTest {
    private fun step(tool: String, summary: String, state: StepState = StepState.Completed) = HostStep("$tool:$summary", tool, summary, state)

    @Test
    fun readsTheOneLineArguments() {
        assertEquals(mapOf("app" to "Clock", "hour" to "7"), StepCaption.args("app=\"Clock\", hour=7"))
        assertEquals("Opening Clock", StepCaption.phrase("open_app", "app=\"Clock\""))
        assertEquals("Setting 7:05", StepCaption.phrase("set_alarm", "hour=7, minute=5"))
        assertEquals("Tapping 7:00", StepCaption.phrase("tap", "id=\"n12\"", label = "7:00"))
        assertEquals("Tapping", StepCaption.phrase("tap", "x=10, y=20"))
        assertEquals("Typing “milk”", StepCaption.phrase("type_text", "text=\"milk\", submit=true"))
        assertEquals("Calling Mum", StepCaption.phrase("phone_call", "to=\"Mum\""))
        assertEquals("Calling Mum on WhatsApp", StepCaption.phrase("phone_call", "to=\"Mum\", app=\"whatsapp\""))
        assertEquals("Calling Mum (video)", StepCaption.phrase("phone_call", "to=\"Mum\", app=\"whatsapp\", video=true"))
        assertEquals("Going back", StepCaption.phrase("global_action", "action=\"back\""))
        assertEquals("Press key", StepCaption.phrase("press_key", "key=\"volume_up\""))
    }

    @Test
    fun theCaptionIsTheStepBeforeAndTheOneUnderWay() {
        val steps = listOf(
            step("open_app", "app=\"Clock\""),
            step("read_screen", ""),
            step("tap", "id=\"n12\"", StepState.Running),
        )
        assertEquals("Opening Clock → tapping 7:00", StepCaption.of(steps, "7:00"))
        assertEquals("Tapping Network & internet", StepCaption.of(listOf(step("tap", "id=\"n3\"", StepState.Running)), "Network & internet"))
        assertEquals("", StepCaption.of(emptyList(), null))
    }
}
