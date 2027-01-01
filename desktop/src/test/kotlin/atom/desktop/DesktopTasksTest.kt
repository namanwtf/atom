package atom.desktop

import atom.automation.schedule.Schedule
import atom.core.io.deleteTreeNoFollow
import atom.core.tool.Risk
import atom.core.tool.ToolContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import java.io.File
import java.nio.file.Files
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class DesktopTasksTest {
    private val dir: File = Files.createTempDirectory("atom-tasks-test").toFile()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val utc: ZoneId = ZoneOffset.UTC

    /** Monday 4 January 2027, 08:00 UTC. */
    private var now = Instant.parse("2027-01-04T08:00:00Z").toEpochMilli()
    private val reminded = mutableListOf<Pair<String, String>>()
    private val asked = mutableListOf<String>()
    private var answer: () -> String = { "Sunny, 21°C." }

    @AfterTest
    fun cleanUp() {
        scope.cancel()
        dir.deleteTreeNoFollow()
    }

    private fun tasks() = DesktopTasks(
        dir, scope,
        run = { t -> asked += t.prompt; answer() },
        remind = { title, text -> synchronized(reminded) { reminded += title to text } },
        clock = { now },
        zone = { utc },
    )

    private fun at(text: String) = Instant.parse(text).toEpochMilli()

    @Test
    fun aReminderShowsAtItsTimeAndRepeats() = runBlocking {
        val tasks = tasks()
        val t = tasks.add("Water", "Drink a glass of water", "daily 09:00", reminder = true).getOrThrow()
        assertEquals(at("2027-01-04T09:00:00Z"), t.nextRunAt)
        assertIs<Schedule.Daily>(t.schedule)
        assertEquals("Daily at 09:00", t.whenText(utc))
        assertEquals("Next: Today 09:00", t.status(running = false, now = now, zone = utc))

        // Not yet.
        assertTrue(tasks.tick().isEmpty())
        now = at("2027-01-04T09:00:20Z")
        tasks.tick().joinAll()
        assertEquals(listOf("Reminder" to "Drink a glass of water"), reminded)
        assertTrue(asked.isEmpty(), "a reminder does not ask the AI")
        val after = assertNotNull(tasks.find(t.id))
        assertEquals("Drink a glass of water", after.lastResult)
        assertEquals(at("2027-01-05T09:00:00Z"), after.nextRunAt)
        // It ran once: the same tick again does nothing.
        assertTrue(tasks.tick().isEmpty())
    }

    @Test
    fun aTaskAsksTheAiAndKeepsTheAnswerAndAOneTimeTaskIsDoneAfter() = runBlocking {
        val tasks = tasks()
        val t = tasks.add("Weather", "Tell me the weather", "in 30m", reminder = false).getOrThrow()
        now += 31 * 60_000L
        tasks.tick().joinAll()
        assertEquals(listOf("Tell me the weather"), asked)
        val done = assertNotNull(tasks.find(t.id))
        assertEquals("Sunny, 21°C.", done.lastResult)
        assertFalse(done.lastFailed)
        assertNull(done.nextRunAt)
        assertEquals("Done", done.status(running = false, now = now, zone = utc))
        assertEquals(listOf("Weather" to "Sunny, 21°C."), reminded)
    }

    @Test
    fun aFailedRunSaysWhyInPlainWords() = runBlocking {
        answer = { error("the AI key is wrong") }
        val tasks = tasks()
        val t = tasks.add("News", "Summarise the news", "every 1h", reminder = false).getOrThrow()
        assertNull(tasks.runNow(t.id))
        kotlinx.coroutines.withTimeout(5_000) { while (tasks.find(t.id)?.lastResult == null) kotlinx.coroutines.delay(20) }
        val failed = assertNotNull(tasks.find(t.id))
        assertTrue(failed.lastFailed)
        assertEquals("It did not work: the AI key is wrong", failed.lastResult)
    }

    @Test
    fun aTimeMissedByMoreThanThreeHoursIsSkippedNotRunLate() = runBlocking {
        val tasks = tasks()
        val t = tasks.add("Water", "Drink water", "daily 09:00", reminder = true).getOrThrow()
        // ATOM was closed (or the computer asleep) from before 9 until 13:00.
        now = at("2027-01-04T13:00:00Z")
        assertTrue(tasks.tick().isEmpty())
        assertTrue(reminded.isEmpty())
        val skipped = assertNotNull(tasks.find(t.id))
        assertEquals(DesktopTasks.MISSED, skipped.lastResult)
        assertEquals(at("2027-01-05T09:00:00Z"), skipped.nextRunAt)

        // Less than three hours late: it still runs, once.
        now = at("2027-01-05T10:30:00Z")
        tasks.tick().joinAll()
        assertEquals(1, reminded.size)
    }

    @Test
    fun pausedTasksWaitAndAreKeptAcrossRestarts() = runBlocking {
        val tasks = tasks()
        val t = tasks.add("Water", "Drink water", "weekdays 9am", reminder = true).getOrThrow()
        tasks.setEnabled(t.id, false)
        now = at("2027-01-04T09:01:00Z")
        assertTrue(tasks.tick().isEmpty())
        assertEquals("Paused", assertNotNull(tasks.find(t.id)).status(false, now, utc))

        // Opened again: the same tasks, still paused; resuming waits for the next time from now.
        val again = tasks()
        assertEquals(listOf(t.id), again.tasks.value.map { it.id })
        again.setEnabled(t.id, true)
        assertEquals(at("2027-01-05T09:00:00Z"), again.find(t.id)?.nextRunAt)
        again.delete(t.id)
        assertTrue(tasks().tasks.value.isEmpty())
    }

    @Test
    fun wordsItCannotUseAreRefusedInPlainWords() {
        val tasks = tasks()
        val bad = tasks.add("x", "y", "sometime soon", reminder = true)
        assertTrue(bad.isFailure)
        assertTrue(bad.exceptionOrNull()!!.message!!.startsWith("ATOM did not understand the time"), bad.exceptionOrNull()!!.message)
        assertTrue(tasks.add("x", "  ", "daily 9:00", reminder = true).isFailure)
        assertTrue(tasks.tasks.value.isEmpty())
    }

    @Test
    fun theChatMakesListsAndPausesTasksAndAsksBeforeMaking() = runBlocking {
        val tasks = tasks()
        val tools = tasks.tools().associateBy { it.spec.name }
        assertEquals(setOf("computer_task_create", "computer_task_list", "computer_task_manage", "computer_task_delete"), tools.keys)
        val create = tools.getValue("computer_task_create")
        assertEquals(Risk.Sensitive, create.risk)
        assertEquals(Risk.Sensitive, tools.getValue("computer_task_delete").risk)
        val args = buildJsonObject {
            put("name", JsonPrimitive("Call Mum"))
            put("prompt", JsonPrimitive("Call Mum"))
            put("schedule", JsonPrimitive("at 18:00"))
            put("reminder", JsonPrimitive(true))
        }
        assertEquals("Make a reminder on this computer (Once at Mon 18:00): \"Call Mum\"", create.approvalText(args))
        val ctx = object : ToolContext {
            override val taskId = "t"
            override suspend fun confirm(action: String) = true
        }
        val made = create.run(args, ctx)
        assertFalse(made.isError, made.text)
        assertTrue("Never show the id" in made.text)
        val id = tasks.tasks.value.single().id
        assertTrue("Call Mum [$id] reminder" in tools.getValue("computer_task_list").run(buildJsonObject { }, ctx).text)
        val manage = tools.getValue("computer_task_manage")
        manage.run(buildJsonObject { put("id", JsonPrimitive(id)); put("action", JsonPrimitive("pause")) }, ctx)
        assertFalse(tasks.tasks.value.single().enabled)
        assertTrue(create.run(buildJsonObject { put("name", JsonPrimitive("x")); put("prompt", JsonPrimitive("x")); put("schedule", JsonPrimitive("whenever")) }, ctx).isError)
        tools.getValue("computer_task_delete").run(buildJsonObject { put("id", JsonPrimitive(id)) }, ctx)
        assertTrue(tasks.tasks.value.isEmpty())
    }
}
