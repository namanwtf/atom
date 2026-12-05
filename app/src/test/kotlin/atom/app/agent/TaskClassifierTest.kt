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
    fun labeledLightSet() = assertLight(
        "set an alarm for 7am",
        "turn on do not disturb",
        "open settings",
        "how much storage is free",
        "what's the battery level",
        "what's on my screen",
        "open youtube",
        "call mom",
        "read my messages",
        "any new notifications",
        "what's my next alarm",
        "turn up the brightness",
        "take a screenshot",
        "silence my phone",
        "what's the weather",
        "who won the cricket match yesterday",
        "define serendipity",
        "what's 15% of 240",
        "fix my wifi",
    )

    @Test
    fun labeledStrongSet() = assertStrong(
        "research the best laptops under 50k and make a table",
        "fix the bug in my python script",
        "build me a website",
        "message John on whatsapp that I'm running late",
        "reply to mom's email",
        "pay my electricity bill",
        "delete all my old screenshots",
        "book a cab to the airport",
        "open swiggy, order my usual, and text the family",
        "organize my photos into albums",
        "summarize this article and email it to my boss",
        "plan a 3-day trip to Goa",
        "clean up my phone storage",
        "compare iphone 15 and pixel 8",
        "help me with my taxes",
        "sort out my phone",
    )

    @Test
    fun otherOneStepRequestsAreLight() = assertLight(
        "Set a timer for 10 minutes",
        "stop the alarm",
        "turn off DND",
        "launch camera",
        "set brightness to 50%",
        "turn the volume down",
        "mute my phone",
        "turn on the flashlight",
        "what time is it",
        "read my clipboard",
        "pause the music",
        "hello",
        "look up the capital of France",
        "what's the news",
        "explain what a router does",
        "delete my 7am alarm",
        "set up an alarm for 6",
        "something is wrong with my phone",
    )

    @Test
    fun politeFillerDoesNotChangeTheVerdict() {
        assertLight("Please set an alarm for 7am.", "Hey Atom, can you turn on do not disturb?", "could you open settings")
        assertStrong("Please pay my electricity bill.", "Hey Atom, can you fix the bug in my code?")
    }

    @Test
    fun moneyMessagingAndDeletionAreStrong() = assertStrong(
        "transfer 500 rupees to my brother",
        "buy a charger",
        "send \$20 on PayPal",
        "cancel my subscription",
        "email my boss that I'm sick",
        "text mom happy birthday",
        "reply to the last message",
        "wipe the downloads folder",
        "uninstall that app",
        "factory reset my phone",
        "free up storage",
    )

    @Test
    fun codingBrowserAndTerminalAreStrong() = assertStrong(
        "write a python script to rename files",
        "vibe code a landing page",
        "why does my kotlin function crash",
        "go to example.com and sign in",
        "download the pdf from that site",
        "run a command in the terminal",
        "write a cover letter",
        "plan a weekend trip",
        "make a list of 10 gift ideas",
    )

    @Test
    fun multiStepAndBigRequestsAreStrong() = assertStrong(
        "open 3 apps and compare prices",
        "open maps then share my location",
        "turn on wifi, turn off bluetooth, and set an alarm",
        "for each photo in my gallery tag the people",
        "automate my morning routine",
        "do the whole setup for my new job",
        "set up my new phone from scratch",
        "get my phone ready for a long flight",
        "troubleshoot why my phone keeps restarting",
    )

    @Test
    fun emptyRequestPlaysSafe() = assertStrong("", "   ")

    @Test
    fun longRequestIsNeverLight() {
        assertStrong("open settings and look at all the different options that are available for me today")
    }

    @Test
    fun heavyToolGroupsPushToStrong() {
        assertEquals(Tier.LIGHT, tier("set an alarm for 7am", setOf("clock", "settings", "messages")))
        for (g in listOf("browser", "terminal", "linux", "sites", "background", "subagents", "automation", "skills")) {
            assertEquals(Tier.STRONG, tier("set an alarm for 7am", setOf("clock", g)), "group $g")
        }
        assertEquals(Tier.STRONG, tier("set an alarm for 7am", setOf("Browser")))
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

    private fun followUp(prompt: String, vararg earlier: String) = TaskClassifier.decideFollowUp(prompt, earlier.toList()).tier

    @Test
    fun bareFollowUpKeepsTheTierOfTheTaskItContinues() {
        val big = "pay my electricity bill"
        for (reply in listOf("Continue where you left off.", "yes", "ok", "go ahead", "do it", "try again", "sounds good")) {
            assertEquals(Tier.STRONG, followUp(reply, big), "follow-up: $reply")
        }
        // Walks back past earlier bare follow-ups to the task itself.
        assertEquals(Tier.STRONG, followUp("continue", "yes", "Continue where you left off.", big))
        // A light task stays light.
        assertEquals(Tier.LIGHT, followUp("yes", "set an alarm for 7am"))
        // No earlier task: judged on its own.
        assertEquals(Tier.LIGHT, followUp("Continue where you left off."))
    }

    @Test
    fun aNewRequestIsJudgedOnItsOwn() {
        val big = "pay my electricity bill"
        assertEquals(Tier.LIGHT, followUp("set an alarm for 7am", big))
        assertEquals(Tier.LIGHT, followUp("turn on do not disturb", big))
        assertEquals(Tier.LIGHT, followUp("what's the weather like in delhi today", big))
        assertEquals(Tier.STRONG, followUp("send it to mom on whatsapp", "set an alarm for 7am"))
    }
}
