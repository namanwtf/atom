package atom.automation

import atom.automation.rule.Action
import atom.automation.rule.Condition
import atom.automation.rule.Rule
import atom.automation.rule.RuleJson
import atom.automation.rule.Trigger
import atom.automation.rule.WaitFor
import atom.core.llm.ToolSpec
import atom.core.tool.schema
import kotlinx.serialization.json.JsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class RuleJsonTest {
    private val tools = listOf(
        ToolSpec("set_charge_limit", "Cap charging", schema { integer("percent", "Limit", required = true) }),
        ToolSpec("set_network_mode", "Set 5G/4G", schema { string("mode", "Mode", required = true) }),
        ToolSpec("set_dnd", "Do not disturb", schema { boolean("on", "On", required = true) }),
    )

    @Test fun parsesMessyModelOutput() {
        val reply = """
            Sure! Here is the rule:
            ```json
            {
              "title": "Night charging",
              "when": {"type": "Charger Plugged In"},
              "if": [{"type": "between", "from": "11 PM", "to": "7am"}],
              "then": [
                {"type": "call_tool", "name": "set_charge_limt", "arguments": "{\"percent\": \"80\"}"},
                {"action": "tool", "tool": "set_network_mode", "params": {"mode": "4g"}},
                {"type": "run_agent", "instruction": "Summarise today's WhatsApp voice notes", "wait_until": "until charging"},
                {"type": "sleep", "duration": "2 min"},
              ]
            }
            ```
        """.trimIndent()
        val r = RuleJson.parse(reply, tools, "Whenever I plug in my charger after 11 PM...")
        assertTrue(r.ok, r.errors.toString())
        val rule = r.rule!!
        assertEquals("Night charging", rule.name)
        assertEquals(Trigger.ChargerConnected, rule.trigger)
        assertEquals(Condition.TimeWindow("23:00", "07:00"), rule.conditions.single())
        val first = assertIs<Action.Tool>(rule.actions[0])
        assertEquals("set_charge_limit", first.tool)
        assertEquals(JsonPrimitive("80"), first.args["percent"])
        assertEquals("set_network_mode", (rule.actions[1] as Action.Tool).tool)
        val agent = assertIs<Action.Agent>(rule.actions[2])
        assertEquals(WaitFor.Charging, agent.waitFor)
        assertEquals(120, (rule.actions[3] as Action.Wait).seconds)
        assertTrue(r.warnings.any { "set_charge_limt" in it })
    }

    @Test fun oneTimeFlagIsReadLeniently() {
        fun once(v: String) = RuleJson.parse("""{"name":"x","trigger":"screen_on","once":$v,"actions":[{"type":"notify","title":"t"}]}""").rule!!.once
        assertEquals(true, once("true"))
        assertEquals(true, once("\"yes\""))
        assertEquals(false, once("false"))
        assertEquals(false, once("\"later\""))
        assertEquals(false, RuleJson.parse("""{"name":"x","trigger":"screen_on","actions":[{"type":"notify","title":"t"}]}""").rule!!.once)
    }

    @Test fun unknownToolBecomesAgentStep() {
        val r = RuleJson.parse("""{"name":"x","trigger":"screen_on","actions":[{"type":"tool","tool":"launch_rocket","args":{}}]}""", tools)
        assertTrue(r.ok)
        assertIs<Action.Agent>(r.rule!!.actions.single())
    }

    @Test fun missingRequiredToolArgumentIsAnError() {
        val r = RuleJson.parse("""{"name":"x","trigger":{"type":"screen_off"},"actions":[{"type":"tool","tool":"set_dnd","args":{}}]}""", tools)
        assertFalse(r.ok)
        assertTrue(r.errors.single().contains("on"))
    }

    @Test fun missingTriggerOrActionsFails() {
        assertFalse(RuleJson.parse("""{"name":"x","actions":[{"type":"notify","title":"hi"}]}""", null).ok)
        assertFalse(RuleJson.parse("""{"name":"x","trigger":"screen_on","actions":[]}""", null).ok)
        assertNull(RuleJson.parse("no json here", null).rule)
    }

    @Test fun normalisesTriggersAndConditions() {
        val r = RuleJson.parse(
            """{"name":"Low","trigger":{"type":"battery_below","level":"15%"},
               "conditions":[{"type":"weekdays"},{"type":"is_charging","value":"no"},{"type":"wifi","network":"Home"}],
               "actions":[{"type":"notification","message":"Low battery at {{battery}}%"}]}""",
            null,
        )
        assertTrue(r.ok, r.errors.toString())
        assertEquals(Trigger.BatteryLevel(15, "below"), r.rule!!.trigger)
        assertEquals(Condition.Days(listOf("mon", "tue", "wed", "thu", "fri")), r.rule!!.conditions[0])
        assertEquals(Condition.Charging(false), r.rule!!.conditions[1])
        assertEquals(Condition.WifiSsid("Home", true), r.rule!!.conditions[2])
        assertEquals(Action.Notify("ATOM", "Low battery at {{battery}}%"), r.rule!!.actions.single())
    }

    @Test fun scheduleTriggerVariants() {
        fun trig(json: String) = RuleJson.parse("""{"name":"t","trigger":$json,"actions":[{"type":"notify","title":"x"}]}""", null).rule!!.trigger
        assertEquals(Trigger.Time("daily 23:00"), trig("""{"type":"time","time":"11pm"}"""))
        assertEquals(Trigger.Time("cron 0 9 * * 1-5"), trig("""{"type":"cron","cron":"0 9 * * 1-5"}"""))
        assertEquals(Trigger.Time("every 30m"), trig("""{"type":"interval","interval_minutes":30}"""))
        assertEquals(Trigger.Time("weekly mon,fri 08:00"), trig("""{"type":"schedule","schedule":"weekly mon,fri 8:00"}"""))
        assertFalse(RuleJson.parse("""{"name":"t","trigger":{"type":"schedule","schedule":"whenever"},"actions":[{"type":"notify","title":"x"}]}""", null).ok)
    }

    @Test fun aTriggerWithoutATypeButWithATimeIsATimeTrigger() {
        fun parse(json: String) = RuleJson.parse("""{"name":"t","trigger":$json,"actions":[{"type":"notify","title":"Drink water"}]}""", null)
        fun trig(json: String) = parse(json).also { assertTrue(it.ok, it.errors.toString()) }.rule!!.trigger
        assertEquals(Trigger.Time("daily 09:00"), trig("""{"time":"09:00"}"""))
        assertEquals(Trigger.Time("daily 09:00"), trig("""{"type":"","schedule":"daily 09:00"}"""))
        assertEquals(Trigger.Time("daily 09:00"), trig("""{"at":"9am"}"""))
        assertEquals(Trigger.Time("daily 09:00"), trig("\"09:00\""))
        assertEquals(Trigger.Time("daily 09:00"), trig("""{"type":"09:00"}"""))
        // A type that is no trigger, but a time is given: read as a time trigger, with a note.
        val r = parse("""{"type":"reminder","time":"09:00"}""")
        assertTrue(r.ok, r.errors.toString())
        assertEquals(Trigger.Time("daily 09:00"), r.rule!!.trigger)
        assertTrue(r.warnings.any { "reminder" in it }, r.warnings.toString())
    }

    @OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)
    @Test fun theKnownTriggerTypesAreEveryTrigger() {
        val names = Trigger.serializer().descriptor.getElementDescriptor(1)
        assertEquals((0 until names.elementsCount).map { names.getElementName(it) }.toSet(), RuleJson.TRIGGER_TYPES)
    }

    @Test fun aRuleAtAStatedTimeDoesNotWaitForChargingUnlessAsked() {
        fun agent(trigger: String, sentence: String) = RuleJson.parse(
            """{"name":"t","trigger":$trigger,"actions":[{"type":"agent","prompt":"Remind me to drink water","wait_for":"charging"}]}""",
            null,
            sentence,
        )
        val r = agent("""{"type":"schedule","schedule":"daily 09:00"}""", "Every day at 9am remind me to drink water.")
        assertTrue(r.ok, r.errors.toString())
        assertEquals(WaitFor.None, (r.rule!!.actions.single() as Action.Agent).waitFor)
        assertTrue(r.warnings.any { "did not ask" in it }, r.warnings.toString())
        // Asked for in the sentence, an event trigger (the model's judgment), or JSON the user edited: kept.
        val asked = agent("""{"type":"schedule","schedule":"daily 01:00"}""", "Every night at 1am, while charging, summarise my notes")
        assertEquals(WaitFor.Charging, (asked.rule!!.actions.single() as Action.Agent).waitFor)
        val event = agent(""""unlocked"""", "When I unlock my phone summarise my notes")
        assertEquals(WaitFor.Charging, (event.rule!!.actions.single() as Action.Agent).waitFor)
        val edited = agent("""{"type":"schedule","schedule":"daily 09:00"}""", "")
        assertEquals(WaitFor.Charging, (edited.rule!!.actions.single() as Action.Agent).waitFor)
    }

    @Test fun aTriggerWithoutATypeOrATimeIsRejectedPlainly() {
        for (json in listOf("""{"type":""}""", """{}""", """{"type":"weather_change","city":"Delhi"}""")) {
            val r = RuleJson.parse("""{"name":"t","trigger":$json,"actions":[{"type":"notify","title":"x"}]}""", null)
            assertFalse(r.ok, json)
            assertTrue(r.errors.any { it.startsWith(RuleJson.UNTYPED_TRIGGER) && "schedule" in it }, r.errors.toString())
            assertTrue(r.errors.none { "Serializer" in it || "polymorphic" in it }, r.errors.toString())
        }
    }

    @Test fun stopUnlessWrapsCondition() {
        val r = RuleJson.parse("""{"name":"t","trigger":"unlocked","actions":[{"type":"only_if","type2":"x","condition":{"type":"battery","above":50}},{"type":"notify","title":"ok"}]}""", null)
        assertTrue(r.ok, r.errors.toString())
        assertEquals(Action.StopUnless(Condition.Battery(min = 50)), r.rule!!.actions[0])
    }

    @Test fun locationNeedsAPlace() {
        val r = RuleJson.parse("""{"name":"Home","trigger":{"type":"arrive","lat":0,"lng":0},"actions":[{"type":"notify","title":"hi"}]}""", null)
        assertFalse(r.ok)
        assertEquals("enter", (r.rule!!.trigger as Trigger.Location).transition)
    }

    @Test fun canonicalJsonRoundTrips() {
        val rule = Rule(
            id = "a",
            name = "n",
            trigger = Trigger.Notification("WhatsApp", "voice"),
            conditions = listOf(Condition.TimeWindow("22:00", "06:00")),
            actions = listOf(Action.Agent("Summarise {{event.text}}", WaitFor.Idle), Action.Wait(5)),
        )
        val back = RuleJson.json.decodeFromString(Rule.serializer(), RuleJson.encode(rule))
        assertEquals(rule, back)
        assertTrue(RuleJson.parse(RuleJson.encode(rule), null).ok)
    }

    // Phone test e, run 51817632868: the small model compiled "When I wake up at 9:00 AM, drink water." into a daily
    // terminal job running `echo 'Wake up and drink water'`, which shows nobody anything.
    @Test fun anEchoStepBecomesANotificationAndATimedOneIsAReminder() {
        val sentence = "When I wake up at 9:00 AM, drink water."
        val reply = """{"name":"Wake up and drink water","trigger":{"type":"schedule","schedule":"daily 09:00"},""" +
            """"actions":[{"type":"tool","tool":"terminal_job_start","args":{"command":"echo 'Wake up and drink water'","kind":"attach","name":"wake_up"}}]}"""
        val r = RuleJson.parse(reply, null, sentence)
        assertTrue(r.ok, r.errors.toString())
        val rule = r.rule!!
        assertEquals(listOf<Action>(Action.Notify("ATOM", "Wake up and drink water")), rule.actions)
        assertTrue(r.warnings.any { "notification" in it })
        val instead = assertNotNull(AutomationTools.scheduledTaskInstead(rule, sentence))
        assertTrue("scheduled_task_create" in instead && "daily 09:00" in instead, instead)
    }

    @Test fun onlyAPlainEchoIsAMessage() {
        assertEquals("Drink water", RuleJson.echoedText("echo 'Drink water'"))
        assertEquals("Don't forget the keys", RuleJson.echoedText("echo \"Don't forget the keys\""))
        assertEquals("Stand up", RuleJson.echoedText("printf 'Stand up\\n'"))
        assertEquals("Stretch now", RuleJson.echoedText("echo -n Stretch now"))
        assertNull(RuleJson.echoedText("echo hi && rm -rf /sdcard/x"))
        assertNull(RuleJson.echoedText("echo hi > /sdcard/log.txt"))
        assertNull(RuleJson.echoedText("echo \"\$HOME\""))
        assertNull(RuleJson.echoedText("echo \$(date)"))
        assertNull(RuleJson.echoedText("cat notes.txt"))
        // A real command keeps its terminal step.
        val r = RuleJson.parse(
            """{"name":"b","trigger":"charger_connected","actions":[{"type":"tool","tool":"terminal_run","args":{"command":"echo ok | tee /sdcard/a"}}]}""",
            null,
        )
        assertIs<Action.Tool>(r.rule!!.actions.single())
    }
}
