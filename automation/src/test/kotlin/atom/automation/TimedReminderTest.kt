package atom.automation

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class TimedReminderTest {
    @Test fun phoneTestESentenceIsADailyScheduledTask() {
        // Phone test e asks "Every day at 9am remind me to drink water."; the compile round alone took 3.5 min there.
        val f = assertNotNull(TimedReminder.find("Every day at 9am remind me to drink water."))
        assertEquals("daily 09:00", f.schedule)
        assertEquals("Remind me to drink water", f.prompt)
        assertEquals("Drink water", f.name)
        assertTrue(f.repeatKnown)
        val text = assertNotNull(TimedReminder.instead("Every day at 9am remind me to drink water."))
        assertTrue("scheduled_task_create" in text, text)
        assertTrue("\"schedule\":\"daily 09:00\"" in text, text)
        assertTrue("\"prompt\":\"Remind me to drink water\"" in text, text)
        assertFalse("runs once" in text, text)
    }

    @Test fun theModelsOwnRewordingIsCaughtToo() {
        // Run 51075674924: the model sent automation_create this sentence, which then failed to compile after 3.5 min.
        val sentence = "When I wake up at 9:00 AM, remind me to drink water."
        val f = assertNotNull(TimedReminder.find(sentence))
        assertEquals("at 09:00", f.schedule)
        assertFalse(f.repeatKnown)
        assertEquals("Remind me to drink water", f.prompt)
        val text = assertNotNull(TimedReminder.instead(sentence))
        assertTrue("\"schedule\":\"at 09:00\"" in text, text)
        assertTrue("daily 09:00" in text, text)
    }

    @Test fun timesAndRepeatsInOtherWords() {
        assertEquals("at 18:00", TimedReminder.find("Remind me at 6pm to call Mum")?.schedule)
        assertEquals("Remind me to call Mum", TimedReminder.find("Remind me at 6pm to call Mum")?.prompt)
        assertEquals("weekdays 07:30", TimedReminder.find("Every weekday at 7:30 remind me to stretch")?.schedule)
        val days = assertNotNull(TimedReminder.find("Mondays and Fridays at 8am tell me to drink water"))
        assertEquals("weekly mon,fri 08:00", days.schedule)
        assertEquals("Tell me to drink water", days.prompt)
        assertEquals("tomorrow 10:00", TimedReminder.find("Tomorrow at 10 am remind me to call the bank")?.schedule)
        assertEquals("daily 21:30", TimedReminder.find("Please remind me to take my pills every night at 9:30 pm.")?.schedule)
    }

    @Test fun eventsConditionsAndPhoneStepsAreStillCompiled() {
        listOf(
            "When I plug in the charger after 11 PM, turn on Do Not Disturb",
            "When I plug in at 11pm remind me to sleep",
            "Remind me to drink water every 2 hours",
            "At 9am remind me to drink water and turn on Wi-Fi",
            "Remind me at 9am if it is raining to take an umbrella",
            "Every day at 8pm tell me when my battery is below 20%",
            "Remind me at 9am and at 5pm to drink water",
            "When I arrive at work at 9am remind me to check in",
        ).forEach { assertNull(TimedReminder.instead(it), it) }
    }

    // Phone test e, runs 51817632868 and 51825848935: the model's sentence lost "remind me" and compiled into a
    // terminal job, then into volume, screen timeout and music steps.
    @Test fun theUsersOwnReminderWinsOverTheModelsSentence() {
        val words = "[Current time: Friday 09:00]\nEvery day at 9am remind me to drink water."
        val text = assertNotNull(TimedReminder.insteadForRequest(words, "When I wake up at 9:00 AM, drink water."))
        assertTrue("scheduled_task_create" in text && "daily 09:00" in text && "Remind me to drink water" in text, text)
        // Another time, or a request that is no reminder, compiles as before.
        assertNull(TimedReminder.insteadForRequest(words, "When I plug in the charger after 11 PM, turn on Do Not Disturb"))
        assertNull(TimedReminder.insteadForRequest("When I plug in the charger at 9am, turn on Do Not Disturb", "When I plug in the charger at 9:00, turn on Do Not Disturb"))
        // Only the latest request counts.
        assertNull(TimedReminder.insteadForRequest("Every day at 9am remind me to drink water.\nAt 9am turn on Wi-Fi", "At 9:00 AM, turn on Wi-Fi"))
    }

    // Phone test e, run 53134241628: the model's sentence kept "remind me" but lost "every day", so read on its own it
    // gave a reminder for once. The user's own request says every day, and it is read first.
    @Test fun theUsersEveryDayIsKeptWhenTheModelsSentenceDropsIt() {
        val words = "Every day at 9am remind me to drink water."
        val sentence = "When I wake up at 9:00 AM, remind me to drink water."
        assertTrue("That runs once" in assertNotNull(TimedReminder.instead(sentence)))
        val text = assertNotNull(TimedReminder.insteadForRequest(words, sentence))
        assertTrue("daily 09:00" in text && "That runs once" !in text, text)
    }
}
