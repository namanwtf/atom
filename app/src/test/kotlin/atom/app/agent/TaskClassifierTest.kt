package atom.app.agent

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class TaskClassifierTest {
    private fun tier(prompt: String, groups: Set<String> = emptySet()) = TaskClassifier.classify(prompt, groups)

    private fun assertLight(vararg prompts: String) {
        for (p in prompts) assertEquals(Tier.LIGHT, tier(p), "expected LIGHT for: $p (${TaskClassifier.decide(p).reason})")
    }

    private fun assertStrong(vararg prompts: String) {
        for (p in prompts) assertEquals(Tier.STRONG, tier(p), "expected STRONG for: $p (${TaskClassifier.decide(p).reason})")
    }

    @Test
    fun oneStepDeviceActionsAreLight() = assertLight(
        "set an alarm for 7am",
        "Set a timer for 10 minutes",
        "stop the alarm",
        "turn on do not disturb",
        "turn off DND",
        "open settings",
        "open YouTube",
        "launch camera",
        "how much storage is free",
        "what's my battery level",
        "what's on my screen",
        "set brightness to 50%",
        "turn the volume down",
        "mute my phone",
        "turn on the flashlight",
        "what time is it",
        "read my clipboard",
        "pause the music",
        "hello",
    )

    @Test
    fun politeFillerDoesNotChangeTheVerdict() = assertLight(
        "Please set an alarm for 7am.",
        "Hey Atom, can you turn on do not disturb?",
        "could you open settings",
    )

    @Test
    fun moneyIsAlwaysStrong() = assertStrong(
        "pay my electricity bill",
        "transfer 500 rupees to my brother",
        "buy a charger",
        "send \$20 on PayPal",
        "cancel my subscription",
    )

    @Test
    fun messagingPeopleIsAlwaysStrong() = assertStrong(
        "message John on WhatsApp that I'm late",
        "email my boss that I'm sick",
        "text mom happy birthday",
        "reply to the last message",
        "call John",
    )

    @Test
    fun deletingOrChangingDataIsAlwaysStrong() = assertStrong(
        "delete all my old screenshots",
        "wipe the downloads folder",
        "uninstall that app",
        "factory reset my phone",
        "free up storage",
    )

    @Test
    fun codingIsAlwaysStrong() = assertStrong(
        "fix this bug in my code",
        "write a python script to rename files",
        "build me an app for tracking habits",
        "vibe code a landing page",
        "why does my kotlin function crash",
    )

    @Test
    fun browserTerminalAndResearchAreStrong() = assertStrong(
        "research the best laptops and make a table",
        "search for cheap flights to Goa",
        "go to example.com and sign in",
        "run a command in the terminal",
        "summarise this article",
        "write a cover letter",
        "compare two phones",
        "plan a weekend trip",
    )

    @Test
    fun multiStepOrMultiAppIsStrong() = assertStrong(
        "open 3 apps and compare prices",
        "open maps then share my location",
        "turn on wifi, turn off bluetooth, and set an alarm",
        "for each photo in my gallery tag the people",
        "automate my morning routine",
    )

    @Test
    fun ambiguousButPlausiblyBigBiasesStrong() = assertStrong(
        "sort out my phone",
        "organize my photos",
        "help me with my taxes",
        "get my phone ready for a long flight",
        "do the whole setup for my new job",
        "make my phone faster",
        "something is wrong with my phone",
        "clean it up",
        "set up my new phone from scratch",
    )

    @Test
    fun emptyOrUnrecognisedRequestsPlaySafe() {
        assertStrong("", "   ", "hmm")
    }

    @Test
    fun longRequestIsNeverLight() {
        assertStrong("open settings and look at all the different options that are available for me today")
    }

    @Test
    fun heavyToolGroupsPushToStrong() {
        assertEquals(Tier.LIGHT, tier("set an alarm for 7am", setOf("clock", "settings")))
        for (g in listOf("browser", "terminal", "linux", "messages", "sites", "background", "subagents", "automation")) {
            assertEquals(Tier.STRONG, tier("set an alarm for 7am", setOf("clock", g)), "group $g")
        }
        assertEquals(Tier.STRONG, tier("set an alarm for 7am", setOf("Browser")))
    }

    @Test
    fun alarmsAreNotMistakenForDestructiveOrSetup() {
        assertLight("delete my 7am alarm", "set up an alarm for 6")
    }

    @Test
    fun decisionCarriesAReason() {
        val light = TaskClassifier.decide("set an alarm for 7am")
        assertEquals(Tier.LIGHT, light.tier)
        assertTrue(light.reason.isNotBlank())
        val strong = TaskClassifier.decide("pay my electricity bill")
        assertEquals(Tier.STRONG, strong.tier)
        assertTrue(strong.reason.contains("money"))
    }
}
