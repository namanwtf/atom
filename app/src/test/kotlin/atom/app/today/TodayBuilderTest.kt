package atom.app.today

import atom.context.sources.Otp
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class TodayBuilderTest {
    private val utc = ZoneId.of("UTC")
    private val min = 60_000L
    private val hour = 60 * min

    private fun at(text: String, zone: ZoneId = utc): Long = LocalDateTime.parse(text).atZone(zone).toInstant().toEpochMilli()

    /** An all-day event as calendar providers store it: UTC midnight to the next UTC midnight. */
    private fun allDay(id: Long, title: String, date: String): CalendarEvent {
        val start = LocalDate.parse(date).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
        return CalendarEvent(id, title, start, start + 24 * hour, allDay = true)
    }

    private fun timed(id: Long, title: String, start: String, minutes: Int, zone: ZoneId = utc): CalendarEvent {
        val s = at(start, zone)
        return CalendarEvent(id, title, s, s + minutes * min, allDay = false)
    }

    private fun inputs(
        now: Long,
        zone: ZoneId = utc,
        events: List<CalendarEvent>? = emptyList(),
        notices: List<ChatNotice>? = emptyList(),
        calls: List<MissedCall>? = emptyList(),
        lastOpened: Map<String, Long> = emptyMap(),
        activeKeys: Set<String>? = null,
        tasks: List<UpcomingTask> = emptyList(),
        nextAlarm: Long? = null,
        finished: List<FinishedRun> = emptyList(),
        seenAt: Long = 0L,
    ) = TodayInputs(now, zone, events, notices, lastOpened, activeKeys, calls, tasks, nextAlarm, finished, seenAt)

    private fun chat(key: String, at: Long, person: String, text: String, pkg: String = "com.whatsapp", app: String = "WhatsApp", category: String? = "msg", conversation: String? = null) =
        ChatNotice(key, at, pkg, app, person, text, conversation, category)

    // ---- Clashes -----------------------------------------------------------------------------------

    @Test
    fun overlappingEventsLeftTodayAreClashes() {
        val now = at("2026-12-08T08:00")
        val m = TodayBuilder.build(
            inputs(
                now,
                events = listOf(
                    timed(1, "Standup", "2026-12-08T10:00", 30),
                    timed(2, "Dentist", "2026-12-08T10:15", 60),
                    // Back to back with the dentist: touching is not a clash.
                    timed(3, "Lunch", "2026-12-08T11:15", 60),
                    // Over by a few minutes only: not a clash.
                    timed(4, "Review", "2026-12-08T12:12", 30),
                    allDay(5, "Ana's birthday", "2026-12-08"),
                ),
            ),
        )
        assertEquals(1, m.clashes.size, "${m.clashes}")
        val c = m.clashes.single()
        assertEquals("Standup", c.first)
        assertEquals("Dentist", c.second)
        assertEquals(at("2026-12-08T10:15"), c.from)
        assertEquals(at("2026-12-08T10:30"), c.until)
        assertEquals("Today: 5 events, 1 clash", BriefText.title(m))
        assertEquals("Standup and Dentist overlap at 10:15. Next: Standup, 10:00", BriefText.body(m, now, utc, use24h = true))
        // Once the overlap has begun, the brief says when it ends.
        assertEquals(
            "Standup and Dentist overlap until 10:30. Next: Standup, 10:00",
            BriefText.body(m, at("2026-12-08T10:20"), utc, use24h = true),
        )
        val rows = TodayRows.top(m, now, utc, use24h = true)
        assertEquals("Clash: Standup / Dentist", rows.first().title)
        assertEquals("10:15–10:30", rows.first().detail)
    }

    @Test
    fun aClashThatIsOverOrTheSameEventTwiceIsNotShown() {
        val now = at("2026-12-08T11:00")
        val m = TodayBuilder.build(
            inputs(
                now,
                events = listOf(
                    timed(1, "Standup", "2026-12-08T10:00", 30),
                    timed(2, "Dentist", "2026-12-08T10:15", 60),
                    // One meeting in two calendars.
                    timed(3, "Planning", "2026-12-08T14:00", 60),
                    timed(4, "planning ", "2026-12-08T14:00", 60),
                ),
            ),
        )
        assertTrue(m.clashes.isEmpty(), "${m.clashes}")
    }

    @Test
    fun aLongEventClashesWithEachOneInsideIt() {
        val events = listOf(
            timed(1, "Workshop", "2026-12-08T09:00", 240),
            timed(2, "Call with Sam", "2026-12-08T10:00", 30),
            timed(3, "Lunch", "2026-12-08T12:00", 60),
        )
        val clashes = TodayBuilder.clashes(events, at("2026-12-08T08:00"))
        assertEquals(listOf("Workshop/Call with Sam", "Workshop/Lunch"), clashes.map { "${it.first}/${it.second}" })
    }

    // ---- Next up -----------------------------------------------------------------------------------

    @Test
    fun nextUpKeepsOnlyEventsThatHaveNotEnded() {
        val now = at("2026-12-08T10:00")
        val m = TodayBuilder.build(
            inputs(
                now,
                events = listOf(
                    timed(1, "Breakfast", "2026-12-08T08:00", 30),
                    timed(2, "Standup", "2026-12-08T09:50", 30),
                    timed(3, "Lunch", "2026-12-08T12:30", 60),
                    timed(4, "Tomorrow's call", "2026-12-09T09:00", 30),
                    allDay(5, "Birthday", "2026-12-08"),
                    allDay(6, "Yesterday's trip", "2026-12-07"),
                ),
            ),
        )
        assertEquals(listOf("Birthday", "Standup", "Lunch"), m.nextUp.map { it.title })
        assertTrue(m.nextUp.first { it.title == "Standup" }.now, "an event under way is marked as now")
        assertFalse(m.nextUp.first { it.title == "Lunch" }.now)
        assertEquals(3, m.eventCount)
    }

    @Test
    fun nextUpIsLimitedButCountsEveryEvent() {
        val now = at("2026-12-08T06:00")
        val events = (0 until 9).map { timed(it.toLong(), "Event $it", "2026-12-08T%02d:00".format(8 + it), 30) }
        val m = TodayBuilder.build(inputs(now, events = events))
        assertEquals(TodayBuilder.MAX_EVENTS, m.nextUp.size)
        assertEquals(9, m.eventCount)
        assertEquals("Event 0", m.nextUp.first().title)
    }

    @Test
    fun dayBoundaryFollowsTheLocalZone() {
        val la = ZoneId.of("America/Los_Angeles")
        // 23:50 in Los Angeles is already the next day in UTC.
        val now = at("2026-12-08T23:50", la)
        val m = TodayBuilder.build(
            inputs(
                now,
                zone = la,
                events = listOf(
                    timed(1, "Late call", "2026-12-08T23:55", 20, la),
                    timed(2, "After midnight", "2026-12-09T00:30", 30, la),
                    allDay(3, "Local today", "2026-12-08"),
                    allDay(4, "Local tomorrow", "2026-12-09"),
                ),
            ),
        )
        assertEquals(listOf("Local today", "Late call"), m.nextUp.map { it.title })
    }

    @Test
    fun allDayEventsUseTheLocalDateEastOfUtc() {
        val kolkata = ZoneId.of("Asia/Kolkata")
        // 00:30 on the 9th in India is still the 8th in UTC: the 9th's all-day event is today's.
        val now = at("2026-12-09T00:30", kolkata)
        val m = TodayBuilder.build(inputs(now, zone = kolkata, events = listOf(allDay(1, "Holiday", "2026-12-09"), allDay(2, "Gone", "2026-12-08"))))
        assertEquals(listOf("Holiday"), m.nextUp.map { it.title })
    }

    @Test
    fun multiDayAllDayEventCoversEachDay() {
        val start = LocalDate.parse("2026-12-07").atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
        val trip = CalendarEvent(1, "Trip", start, start + 3 * 24 * hour, allDay = true)
        assertEquals(1, TodayBuilder.build(inputs(at("2026-12-09T12:00"), events = listOf(trip))).nextUp.size)
        assertEquals(0, TodayBuilder.build(inputs(at("2026-12-10T12:00"), events = listOf(trip))).nextUp.size)
    }

    // ---- Hidden sections and nudges ----------------------------------------------------------------

    @Test
    fun emptySectionsAreHidden() {
        val m = TodayBuilder.build(inputs(at("2026-12-08T10:00")))
        assertTrue(m.isEmpty)
        assertTrue(m.nextUp.isEmpty() && m.messages.isEmpty() && m.missedCalls.isEmpty() && m.atom.isEmpty())
        assertFalse(m.calendarNudge)
        assertFalse(m.notificationNudge)
    }

    @Test
    fun missingCalendarPermissionShowsTheNudgeOnly() {
        val m = TodayBuilder.build(inputs(at("2026-12-08T10:00"), events = null))
        assertTrue(m.calendarNudge)
        assertTrue(m.isEmpty)
    }

    @Test
    fun missingCallPermissionHidesCallsWithoutANudge() {
        val m = TodayBuilder.build(inputs(at("2026-12-08T10:00"), calls = null))
        assertTrue(m.missedCalls.isEmpty())
        assertTrue(m.isEmpty)
    }

    // ---- Messages waiting --------------------------------------------------------------------------

    @Test
    fun chatsAreGroupedByPersonAndAppNewestFirst() {
        val now = at("2026-12-08T10:00")
        val m = TodayBuilder.build(
            inputs(
                now,
                notices = listOf(
                    chat("a", now - 30 * min, "Sam", "Are we on for lunch?"),
                    chat("a", now - 5 * min, "Sam", "Are we on for lunch?\nI can book"),
                    chat("b", now - 10 * min, "Sam", "Hi from Telegram", pkg = "org.telegram.messenger", app = "Telegram", category = null),
                    chat("c", now - 20 * min, "Lee", "Chapter 5", pkg = "org.telegram.messenger", app = "Telegram", category = null, conversation = "Book club"),
                ),
            ),
        )
        assertEquals(listOf("Sam" to "WhatsApp", "Sam" to "Telegram", "Book club" to "Telegram"), m.messages.map { it.person to it.app })
        val sam = m.messages.first()
        assertEquals(2, sam.count, "two different messages from Sam on WhatsApp")
        assertEquals("I can book", sam.preview, "the newest line is the preview")
        assertEquals(now - 5 * min, sam.at)
    }

    @Test
    fun chatsAreLimitedToFiveButAllCounted() {
        val now = at("2026-12-08T10:00")
        val notices = (1..8).map { chat("k$it", now - it * min, "Person $it", "hello $it") }
        val m = TodayBuilder.build(inputs(now, notices = notices))
        assertEquals(TodayBuilder.MAX_CHATS, m.messages.size)
        assertEquals(8, m.chatCount)
        assertEquals("Person 1", m.messages.first().person)
    }

    @Test
    fun onlyMessagesCountAsChats() {
        val now = at("2026-12-08T10:00")
        val m = TodayBuilder.build(
            inputs(
                now,
                notices = listOf(
                    chat("d", now - min, "Download complete", "file.zip", pkg = "com.android.providers.downloads", app = "Downloads", category = null),
                    chat("e", now - min, "50% off today", "Shop now", pkg = "com.shop", app = "Shop", category = "promo"),
                    chat("f", now - min, "Ana", "Call me", pkg = "com.other.chat", app = "Chat", category = "msg"),
                ),
            ),
        )
        assertEquals(listOf("Ana"), m.messages.map { it.person })
    }

    @Test
    fun chatsReadInTheAppOrDismissedOrOldAreNotWaiting() {
        val now = at("2026-12-08T10:00")
        val notices = listOf(
            chat("w1", now - 50 * min, "Sam", "before I opened WhatsApp"),
            chat("w2", now - 5 * min, "Ana", "after I opened WhatsApp"),
            chat("w3", now - 3 * min, "Gone", "dismissed from the shade"),
            chat("t1", now - 25 * hour, "Old", "yesterday morning", pkg = "org.telegram.messenger", app = "Telegram"),
        )
        val m = TodayBuilder.build(
            inputs(now, notices = notices, lastOpened = mapOf("com.whatsapp" to now - 20 * min), activeKeys = setOf("w1", "w2", "t1")),
        )
        assertEquals(listOf("Ana"), m.messages.map { it.person })
    }

    @Test
    fun withoutNotificationAccessTheNudgeShows() {
        val m = TodayBuilder.build(inputs(at("2026-12-08T10:00"), notices = null))
        assertTrue(m.notificationNudge)
        assertTrue(m.messages.isEmpty())
    }

    @Test
    fun oneTimeCodesAreHiddenInPreviews() {
        assertEquals("Your verification code is ••••. Do not share it.", TodayBuilder.preview("Your verification code is 482913. Do not share it.", Otp::extract))
        assertEquals("Use code •••• to sign in", TodayBuilder.preview("Use code 123-456 to sign in", Otp::extract))
        assertEquals("Meet at gate 4521", TodayBuilder.preview("Meet at gate 4521", Otp::extract))
    }

    @Test
    fun longPreviewsAreCut() {
        val p = TodayBuilder.preview("x".repeat(200))
        assertTrue(p.length <= 90)
        assertTrue(p.endsWith("…"))
    }

    // ---- Missed calls ------------------------------------------------------------------------------

    @Test
    fun missedCallsAreTodaysOnlyAndGroupedByNumber() {
        val now = at("2026-12-08T10:00")
        val m = TodayBuilder.build(
            inputs(
                now,
                calls = listOf(
                    MissedCall("+1 555 0100", "Mum", now - 30 * min),
                    MissedCall("+15550100", "Mum", now - 60 * min),
                    MissedCall("+15550199", null, now - 10 * min),
                    MissedCall("+15550111", "Yesterday", at("2026-12-07T22:00")),
                ),
            ),
        )
        assertEquals(listOf("+15550199" to 1, "Mum" to 2), m.missedCalls.map { it.who to it.count })
        assertEquals(3, m.missedCallCount)
    }

    // ---- Coming up from ATOM -----------------------------------------------------------------------

    @Test
    fun atomRowsShowNewResultsThenTheNextDay() {
        val now = at("2026-12-08T10:00")
        val m = TodayBuilder.build(
            inputs(
                now,
                tasks = listOf(
                    UpcomingTask("t1", "News digest", now + 2 * hour),
                    UpcomingTask("t2", "Weekly report", now + 3 * 24 * hour),
                ),
                nextAlarm = now + 20 * hour,
                finished = listOf(
                    FinishedRun("t1", "News digest", now - 30 * min, failed = false, summary = "", conversationId = "c1"),
                    FinishedRun("t3", "Price watch", now - 3 * hour, failed = true, summary = "", conversationId = null),
                ),
                seenAt = now - hour,
            ),
        )
        assertEquals(3, m.atom.size)
        val result = m.atom[0] as AtomItem.Result
        assertEquals("c1", result.conversationId)
        assertTrue(m.atom[1] is AtomItem.Task)
        assertTrue(m.atom[2] is AtomItem.Alarm)
    }

    // ---- Brief -------------------------------------------------------------------------------------

    private fun model(events: Int, chats: Int, calls: Int) = TodayModel(eventCount = events, chatCount = chats, missedCallCount = calls)

    @Test
    fun briefSaysSoWhenThereIsNothing() {
        assertEquals("Today: nothing on your calendar, no chats waiting", BriefText.title(model(0, 0, 0)))
    }

    @Test
    fun briefUsesSingularForOne() {
        assertEquals("Today: 1 event, 1 chat waiting, 1 missed call", BriefText.title(model(1, 1, 1)))
    }

    @Test
    fun briefUsesPluralForMany() {
        assertEquals("Today: 3 events, 5 chats waiting, 2 missed calls", BriefText.title(model(3, 5, 2)))
    }

    @Test
    fun briefLeavesOutWhatIsZero() {
        assertEquals("Today: 2 events", BriefText.title(model(2, 0, 0)))
        assertEquals("Today: 4 chats waiting, 1 missed call", BriefText.title(model(0, 4, 1)))
    }

    @Test
    fun briefBodyNamesTheNextTimedEvent() {
        val now = at("2026-12-08T07:00")
        val m = TodayBuilder.build(inputs(now, events = listOf(allDay(1, "Birthday", "2026-12-08"), timed(2, "Standup", "2026-12-08T09:30", 15))))
        assertEquals("Next: Standup, 09:30", BriefText.body(m, now, utc, use24h = true))
        assertEquals("Next: Standup, 9:30 AM", BriefText.body(m, now, utc, use24h = false))
        assertEquals("Tap to see your day.", BriefText.body(TodayModel(), now, utc, use24h = true))
    }

    // ---- Widget rows -------------------------------------------------------------------------------

    @Test
    fun widgetTakesOneOfEachKindFirst() {
        val now = at("2026-12-08T10:00")
        val m = TodayBuilder.build(
            inputs(
                now,
                events = listOf(timed(1, "Standup", "2026-12-08T11:00", 15), timed(2, "Lunch", "2026-12-08T12:30", 60)),
                notices = listOf(chat("a", now - min, "Sam", "Lunch?"), chat("b", now - 2 * min, "Ana", "Hi")),
                calls = listOf(MissedCall("+1", "Mum", now - 5 * min)),
            ),
        )
        val rows = TodayRows.top(m, now, utc, use24h = true)
        assertEquals(listOf(WidgetRow.Kind.Event, WidgetRow.Kind.Chat, WidgetRow.Kind.Call), rows.map { it.kind })
        assertEquals("Standup", rows[0].title)
        assertEquals("11:00", rows[0].detail)
        assertEquals("Sam · WhatsApp", rows[1].title)
        assertEquals("Missed call: Mum", rows[2].title)
    }

    @Test
    fun widgetFillsUpFromTheRestAndIsEmptyWhenNothingWaits() {
        val now = at("2026-12-08T10:00")
        val m = TodayBuilder.build(inputs(now, events = listOf(timed(1, "A", "2026-12-08T11:00", 15), timed(2, "B", "2026-12-08T12:00", 15), timed(3, "C", "2026-12-08T13:00", 15), timed(4, "D", "2026-12-08T14:00", 15))))
        assertEquals(listOf("A", "B", "C"), TodayRows.top(m, now, utc, use24h = true).map { it.title })
        assertTrue(TodayRows.top(TodayModel(), now, utc, use24h = true).isEmpty())
    }

    // ---- From your apps ----------------------------------------------------------------------------

    @Test
    fun workAppsAndMailShowUnderTheirAppNotNoise() {
        val now = at("2026-12-08T10:00")
        val m = TodayBuilder.build(
            inputs(
                now,
                notices = listOf(
                    chat("t1", now - 30 * min, "Leave request", "Ravi asked for leave on Friday", pkg = "com.transsion.oa", app = "Transsioner", category = null),
                    chat("t2", now - 10 * min, "Approval pending", "Purchase order 4411 needs you", pkg = "com.transsion.oa", app = "Transsioner", category = null),
                    chat("g1", now - 20 * min, "Invoice December", "Your invoice is ready", pkg = "com.google.android.gm", app = "Gmail", category = "email"),
                    chat("n1", now - min, "Playing", "Song", pkg = "com.spotify.music", app = "Spotify", category = "transport"),
                    chat("n2", now - min, "50% off", "Shop now", pkg = "com.shop", app = "Shop", category = "promo"),
                    chat("n3", now - min, "Downloading", "file.zip", pkg = "com.android.providers.downloads", app = "Downloads", category = null),
                    chat("w1", now - min, "Ana", "Lunch?"),
                ),
            ),
        )
        assertEquals(listOf("Transsioner", "Gmail"), m.apps.map { it.app })
        assertEquals(2, m.apps[0].count)
        assertEquals("Approval pending", m.apps[0].title)
        assertEquals(listOf("Ana"), m.messages.map { it.person })
        assertEquals("Today: 1 chat waiting, 2 apps with news", BriefText.title(m))
    }

    @Test
    fun anAppOpenedSinceIsNotNews() {
        val now = at("2026-12-08T10:00")
        val m = TodayBuilder.build(
            inputs(
                now,
                notices = listOf(chat("t1", now - 30 * min, "Leave request", "Ravi", pkg = "com.transsion.oa", app = "Transsioner", category = null)),
                lastOpened = mapOf("com.transsion.oa" to now - 5 * min),
            ),
        )
        assertTrue(m.apps.isEmpty())
    }

    @Test
    fun severalBirthdaysShareOneRowAfterTimedEvents() {
        val now = at("2026-12-08T10:00")
        val m = TodayBuilder.build(
            inputs(
                now,
                events = listOf(
                    allDay(1, "Alejandro Gallardo's birthday", "2026-12-08"),
                    allDay(2, "Kaajal Vashisht's birthday", "2026-12-08"),
                    allDay(3, "Varshu Surukutla's birthday", "2026-12-08"),
                    timed(4, "Design review", "2026-12-08T15:00", 30),
                ),
                notices = listOf(chat("t1", now - min, "Approval pending", "PO 4411", pkg = "com.transsion.oa", app = "Transsioner", category = null)),
            ),
        )
        val rows = TodayRows.top(m, now, utc, use24h = true)
        assertEquals(listOf("Design review", "Transsioner", "Birthdays: Alejandro Gallardo, Kaajal Vashisht, Varshu Surukutla"), rows.map { it.title })
        assertEquals("Approval pending: PO 4411", rows[1].detail)
    }

    @Test
    fun theStoryComesFirstOnTheCard() {
        val now = at("2026-12-08T10:00")
        val m = TodayBuilder.build(inputs(now, events = listOf(timed(1, "Standup", "2026-12-08T11:00", 15))))
        val story = listOf(StoryLine("Transsioner", "Approve PO 4411 for Ravi"), StoryLine("Slack", "Asha asked for the deck"), StoryLine("Gmail", "Invoice"))
        val rows = TodayRows.top(m, now, utc, use24h = true, story = story)
        assertEquals(listOf(WidgetRow.Kind.Story, WidgetRow.Kind.Story, WidgetRow.Kind.Event), rows.map { it.kind })
        assertEquals("Approve PO 4411 for Ravi", rows[0].title)
        assertEquals("Transsioner", rows[0].detail)
    }

    // ---- Scheduling helpers ------------------------------------------------------------------------

    @Test
    fun widgetRedrawsAtMostOncePerMinute() {
        assertEquals(0L, WidgetThrottle.delay(now = 100_000L, lastUpdate = 0L))
        assertEquals(0L, WidgetThrottle.delay(now = 200_000L, lastUpdate = 100_000L))
        assertEquals(45_000L, WidgetThrottle.delay(now = 115_000L, lastUpdate = 100_000L))
    }

    @Test
    fun dailyTimeIsTheNextOccurrence() {
        assertEquals(at("2026-12-08T08:00"), DailyTime.next(at("2026-12-08T07:59"), 8 * 60, utc))
        assertEquals(at("2026-12-09T08:00"), DailyTime.next(at("2026-12-08T08:00"), 8 * 60, utc))
        assertEquals(at("2026-12-09T00:01"), DailyTime.nextDay(at("2026-12-08T23:59"), utc))
    }

    @Test
    fun dailyTimeSkipsForwardOverADaylightSavingGap() {
        val ny = ZoneId.of("America/New_York")
        // 2026-03-08: 02:00 to 03:00 does not exist in New York.
        val next = DailyTime.next(at("2026-03-08T01:00", ny), 2 * 60 + 30, ny)
        assertEquals(at("2026-03-08T03:30", ny), next)
    }

    @Test
    fun chatRowsAreTheReplyPrompt() {
        val g = ChatGroup("Sam", "WhatsApp", "com.whatsapp", "Lunch?", 0L, 1)
        assertEquals("Reply to Sam on WhatsApp: ", TodayPrompts.reply(g))
        assertNull(TodayBuilder.build(inputs(at("2026-12-08T10:00"))).messages.firstOrNull())
    }
}
