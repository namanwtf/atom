package atom.automation

import atom.automation.rule.Action
import atom.automation.rule.CompileResult
import atom.automation.rule.Rule
import atom.automation.rule.RuleJson
import atom.automation.rule.Trigger
import atom.automation.rule.WaitFor
import kotlinx.serialization.json.JsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class StepCapabilitiesTest {
    @Test fun olderRulesGetTheStepDefault() {
        val r = RuleJson.parse("""{"name":"x","trigger":"screen_on","actions":[{"type":"notify","title":"hi"}]}""", null)
        assertTrue(r.ok, r.errors.toString())
        assertEquals(Capability.STEP_DEFAULT, r.rule!!.stepCapabilities)
    }

    @Test fun stepCapabilitiesAreParsedAndRoundTrip() {
        val r = RuleJson.parse(
            """{"name":"x","trigger":"screen_on","step_capabilities":["device_control","nonsense"],"actions":[{"type":"notify","title":"hi"}]}""",
            null,
        )
        assertTrue(r.ok, r.errors.toString())
        val rule = r.rule!!
        assertEquals(setOf(Capability.DeviceControl), rule.stepCapabilities)
        assertEquals(rule, RuleJson.json.decodeFromString(Rule.serializer(), RuleJson.encode(rule)))
    }

    @Test fun stepDefaultNeverOpensTheAutomationTools() {
        assertFalse(CapabilityTools.allows(Capability.STEP_DEFAULT, ToolFamily.Automation))
        assertTrue(CapabilityTools.allows(Capability.STEP_DEFAULT, ToolFamily.DeviceControl))
    }

    @Test fun approvalShowsWhatTheAutomationCompilesTo() {
        val rule = Rule(
            name = "Night charge",
            trigger = Trigger.ChargerConnected,
            actions = listOf(
                Action.Tool("set_dnd", JsonObject(emptyMap())),
                Action.Agent("Summarise the news", WaitFor.None, setOf(Capability.Web)),
            ),
            stepCapabilities = setOf(Capability.DeviceControl),
        )
        val text = AutomationTools.approvalPreview(CompileResult(rule))
        assertTrue("Night charge" in text, text)
        assertTrue("Charger connected" in text, text)
        assertTrue("may use: ${Capability.Web.label}" in text, text)
        assertTrue("Direct steps may use: ${Capability.DeviceControl.label}" in text, text)
    }

    @Test fun aFailedCompileTellsTheModelWhatToCallInstead() {
        val text = AutomationTools.notCompiled(CompileResult(null, errors = listOf("The trigger has no type")))
        assertTrue("The trigger has no type" in text, text)
        assertTrue("scheduled_task_create" in text && "schedule" in text && "prompt" in text, text)
        assertTrue("When <event>, <action>" in text, text)
        assertTrue("not asked" in text, text)
    }

    @Test fun aReminderAtATimeIsSentToScheduledTasksWithArgumentsToCopy() {
        val rule = Rule(
            name = "Morning Water Reminder",
            trigger = Trigger.Time("daily 09:00"),
            actions = listOf(Action.Agent("Set the reminder to drink water at 9:00 AM?", WaitFor.Charging)),
        )
        val text = assertNotNull(AutomationTools.scheduledTaskInstead(rule, "Every day at 9am remind me to drink water."))
        assertTrue("scheduled_task_create" in text, text)
        assertTrue(""""schedule":"daily 09:00"""" in text, text)
        assertTrue(""""prompt":"Remind me to drink water"""" in text, text)
        assertTrue(""""name":"Morning Water Reminder"""" in text, text)
        assertTrue("not asked" in text, text)
    }

    @Test fun aNotificationAtATimeIsAScheduledTaskToo() {
        val rule = Rule(name = "Water", trigger = Trigger.Time("weekly mon,fri 08:00"), actions = listOf(Action.Notify("Drink water")))
        val text = assertNotNull(AutomationTools.scheduledTaskInstead(rule, "Mondays and Fridays at 8 tell me to drink water"))
        assertTrue(""""schedule":"weekly mon,fri 08:00"""" in text, text)
        assertTrue(""""prompt":"Remind me: Drink water"""" in text, text)
    }

    @Test fun aOneTimeReminderGetsAOneTimeSchedule() {
        val rule = Rule(name = "Call", once = true, trigger = Trigger.Time("daily 18:00"), actions = listOf(Action.Notify("ATOM", "Call Mum")))
        val text = assertNotNull(AutomationTools.scheduledTaskInstead(rule, "Remind me at 6pm to call Mum"))
        assertTrue(""""schedule":"at 18:00"""" in text, text)
        assertTrue(""""prompt":"Remind me at 6pm to call Mum"""" in text, text)
    }

    @Test fun realAutomationsStillSave() {
        val dnd = Action.Tool("set_dnd", JsonObject(emptyMap()))
        // A timed rule with a direct device step runs without the model: it stays an automation.
        assertEquals(null, AutomationTools.scheduledTaskInstead(Rule(name = "Night", trigger = Trigger.Time("daily 23:00"), actions = listOf(dnd)), "At 11pm turn on DND"))
        assertEquals(null, AutomationTools.scheduledTaskInstead(
            Rule(name = "Night", trigger = Trigger.Time("daily 23:00"), actions = listOf(Action.Notify("Bed"), dnd)), "At 11pm remind me and turn on DND",
        ))
        // An event starts it, or a condition decides it: not a plain reminder.
        assertEquals(null, AutomationTools.scheduledTaskInstead(Rule(name = "Plug", trigger = Trigger.ChargerConnected, actions = listOf(Action.Notify("Charging"))), ""))
        assertEquals(null, AutomationTools.scheduledTaskInstead(
            Rule(name = "Low", trigger = Trigger.Time("daily 21:00"), conditions = listOf(atom.automation.rule.Condition.Battery(max = 30)), actions = listOf(Action.Notify("Charge"))), "",
        ))
    }

    @Test fun approvalForAFailedCompileSaysSo() {
        val text = AutomationTools.approvalPreview(CompileResult(null, errors = listOf("no trigger")))
        assertTrue("could not be compiled" in text && "no trigger" in text, text)
    }
}
