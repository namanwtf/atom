package atom.app.link

import atom.core.agent.Agent
import atom.core.agent.AgentConfig
import atom.core.agent.AgentEvent
import atom.core.agent.StopReason
import atom.core.agent.ToolGate
import atom.core.llm.ChatMessage
import atom.core.llm.EngineCapabilities
import atom.core.llm.FinishReason
import atom.core.llm.LlmEngine
import atom.core.llm.LlmEvent
import atom.core.llm.LlmRequest
import atom.core.llm.ToolCall
import atom.core.llm.ToolSpec
import atom.core.tool.ApprovalRequest
import atom.core.tool.Risk
import atom.core.tool.Tool
import atom.core.tool.ToolContext
import atom.core.tool.ToolRegistry
import atom.core.tool.ToolResult
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Each kind of nudge end to end, the way Engram hands it to ATOM: `agent.prepare`, `agent.prepared`, `agent.act` and
 * `agent.status` on [AgentDesk] (the same code the phone runs), with ATOM's real agent loop and gate, a scripted model
 * and fake phone tools. What is checked is what the person sees: the draft, who gets what, what asks first, and the
 * plain answer Engram shows.
 */
class AgentDeskTest {
    private fun obj(s: String): JsonObject = Json.parseToJsonElement(s).jsonObject

    private fun AgentLink.Stated.pair() = status to message

    // ------------------------------------------------------------------ The phone, the person, the model

    /** The tools a nudge's task uses, recording what they did. */
    private class Phone {
        val sent = ArrayList<Triple<String, String, String>>()
        val created = ArrayList<String>()
        val deleted = ArrayList<String>()
        val called = ArrayList<String>()
        val opened = ArrayList<String>()

        private fun tool(name: String, level: Risk, body: (JsonObject) -> String): Tool = object : Tool {
            override val spec = ToolSpec(name, "Test $name.", JsonObject(emptyMap()))
            override val risk = level
            override suspend fun run(args: JsonObject, ctx: ToolContext) = ToolResult.ok(body(args))
        }

        private fun JsonObject.s(key: String): String = (this[key] as? JsonPrimitive)?.contentOrNull.orEmpty()

        fun tools(): List<Tool> = listOf(
            tool("send_message", Risk.Act) { a -> sent += Triple(a.s("to"), a.s("text"), a.s("app").ifEmpty { "sms" }); "Outcome: done. The message left the box." },
            tool("calendar_search", Risk.Read) { "Free: tomorrow 15:00-16:00. Busy: tomorrow 10:00-11:00 Standup." },
            tool("calendar_create", Risk.Act) { a -> created += a.s("title"); "Outcome: done. Added \"${a.s("title")}\" (verified)." },
            tool("calendar_delete", Risk.Act) { a -> deleted += a.s("event_id"); "Deleted (verified)." },
            tool("phone_call", Risk.Act) { a -> called += a.s("to"); "Outcome: done. Calling." },
            tool("open_url", Risk.Act) { a -> opened += a.s("url"); "Opened." },
        )
    }

    /** Answers ATOM's approval prompts the way the person would, and keeps every question. */
    private class Person(private val yes: (String) -> Boolean = { true }) : ToolContext {
        val asked = ArrayList<String>()
        override val taskId = "run-1"
        override suspend fun confirm(action: String) = approve(ApprovalRequest(action))
        override suspend fun approve(request: ApprovalRequest): Boolean {
            asked += request.action
            return yes(request.action)
        }
    }

    /** A model that answers with the next scripted turn; the last one repeats. */
    private class Script(private val turns: List<List<LlmEvent>>) : LlmEngine {
        val requests = ArrayList<LlmRequest>()
        override val id = "scripted"
        override val capabilities = EngineCapabilities(nativeToolCalls = true, vision = false, contextWindow = 32_000, onDevice = false)
        override fun stream(request: LlmRequest): Flow<LlmEvent> = flow {
            requests += request
            turns[minOf(requests.size - 1, turns.lastIndex)].forEach { emit(it) }
        }
    }

    private var callNo = 0

    private fun call(name: String, args: String) =
        listOf(LlmEvent.ToolCallReady(ToolCall("c${++callNo}", name, args)), LlmEvent.Finished(FinishReason.ToolCalls))

    private fun say(text: String) = listOf(LlmEvent.TextDelta(text), LlmEvent.Finished(FinishReason.Stop))

    /** The model behind `agent.prepare`. */
    private class Drafter(var reply: String, var onDevice: Boolean = true) : CosmosAi.Backend {
        val asks = ArrayList<CosmosAi.Ask>()
        override suspend fun models() =
            listOf(if (onDevice) CosmosAi.Model("local:m", "M", onDevice = true) else CosmosAi.Model("cloud:m", "M", onDevice = false))
        override suspend fun generate(ask: CosmosAi.Ask, system: String, user: String): CosmosAi.Answer {
            asks += ask
            if (ask.onDeviceOnly && !onDevice) throw CosmosAi.cloudRefused()
            return CosmosAi.Answer(reply, if (onDevice) "local:m" else "cloud:m", onDevice = onDevice)
        }
    }

    private class Memory(private val clock: () -> Long) : AgentDesk.Store {
        var state = AgentLink.State()
        override fun load() = state
        override fun update(change: (AgentLink.State) -> AgentLink.State) {
            state = change(AgentLink.prune(state, clock()))
        }
    }

    /** ATOM's task runner, here: the real agent loop with the task's gate in place, run to its end. */
    private inner class Runs(private val phone: Phone, private val person: Person) : AgentDesk.Runs {
        val jobs = ArrayList<AgentDesk.Job>()
        val lives = HashMap<String, AgentDesk.Live>()
        val followed = ArrayList<AgentLink.Task>()
        var script: List<List<LlmEvent>> = listOf(say("Done."))
        var startFails = false

        override suspend fun start(job: AgentDesk.Job): String? {
            if (startFails) return null
            jobs += job
            val id = "c-${jobs.size}"
            val policy: suspend (Tool, JsonObject, ToolContext) -> ToolResult? = { tool, args, ctx -> job.gate.check(tool, args, ctx, screenSend = false) }
            ToolGate.policies += policy
            try {
                val events = Agent(Script(script), ToolRegistry(phone.tools()), AgentConfig("m", "sys", maxSteps = 8, contextWindow = 32_000))
                    .run(listOf(ChatMessage.user(job.prompt)), person, replay = job.gate.firstSend(emptySet())).toList()
                val done = events.filterIsInstance<AgentEvent.Done>().lastOrNull()
                val outcome = when (done?.reason) {
                    null -> "Failed"
                    StopReason.Completed -> "Completed"
                    StopReason.OutputLimit -> "OutputLimit"
                    else -> "StepLimit"
                }
                val unsent = job.gate.approval != null && !job.gate.approvedSent
                lives[id] = AgentDesk.Live(false, null, outcome, done?.finalText, null, job.gate.declined, job.gate.changed, unsent)
            } finally {
                ToolGate.policies -= policy
            }
            return id
        }

        override fun live(conversationId: String) = lives[conversationId]

        override fun follow(task: AgentLink.Task) {
            followed += task
        }
    }

    private class World(val desk: AgentDesk, val runs: AgentDeskTest.Runs, val phone: Phone, val person: Person, val drafter: Drafter, val store: Memory)

    private var clock = 1_000_000_000_000L

    private fun TestScope.world(person: Person = Person(), draft: String = "Summary: A wish.\nDraft:\nHappy birthday!"): World {
        val phone = Phone()
        val runs = Runs(phone, person)
        val drafter = Drafter(draft)
        val store = Memory { clock }
        var n = 0
        val desk = AgentDesk("engram", store, runs, drafter, this, Mutex(), token = { "%04d".format(++n) }, now = { clock })
        return World(desk, runs, phone, person, drafter, store)
    }

    @AfterTest fun noRuleLeftBehind() {
        assertTrue(ToolGate.policies.isEmpty(), "every test removes the rule it added")
    }

    private val sam = """{"name":"Sam","phone":"+91 98765 43210","app":"WhatsApp"}"""

    private fun birthday(extra: String = "") = obj(
        """{"id":"n_bday_sam","kind":"birthday","title":"Sam's birthday","instruction":"Write a short birthday wish for the person.",""" +
            """"signal":{"kind":"birthday","title":"Sam's birthday","people":[$sam]}$extra}""",
    )

    // ------------------------------------------------------------------ No on-device model

    @Test fun workThatMustStayOnThePhoneIsRefusedAtOnceWhenNoOnDeviceModelIsHere() = runTest {
        val w = world()
        w.drafter.onDevice = false
        val refused = runCatching { w.desk.prepare(AgentLink.prepare(birthday())) }.exceptionOrNull()
        assertTrue(refused is CosmosAi.Refused, "refused, not a preparation that fails later: $refused")
        assertEquals(-32011, refused.code)
        assertEquals("cloud_refused", refused.name)
        assertTrue(w.store.state.prepared.isEmpty(), "nothing is kept")
        assertTrue(w.drafter.asks.isEmpty(), "no model ran")

        val preparedId = w.desk.prepare(AgentLink.prepare(birthday(""","privacy":"allow_cloud"""")))
        advanceUntilIdle()
        assertEquals(AgentLink.READY, w.desk.prepared(preparedId).status, "once the person allows the online model, it prepares")
    }

    // ------------------------------------------------------------------ Birthday: the wish, sent on one tap

    @Test fun aBirthdayWishIsDraftedShortAndSentExactlyAsShownOnOneTap() = runTest {
        val w = world(draft = "Summary: A short wish for Sam.\nDraft:\nHappy birthday, Sam! Have a lovely year ahead.\nBest,\n[Your Name]")
        val preparedId = w.desk.prepare(AgentLink.prepare(birthday()))
        assertEquals(AgentLink.PENDING, w.desk.prepared(preparedId).status, "the model has not answered yet")
        advanceUntilIdle()
        val ready = w.desk.prepared(preparedId)
        assertEquals(AgentLink.READY, ready.status)
        assertEquals("Happy birthday, Sam! Have a lovely year ahead.", ready.draft, "no placeholder or empty sign-off is left to send")
        val asked = w.drafter.asks.single().instructions
        assertTrue("under 40 words" in asked && "to Sam" in asked && "no signature" in asked, asked)
        // The same nudge asked again while kept: the same preparation, no second model call.
        assertEquals(preparedId, w.desk.prepare(AgentLink.prepare(birthday())))
        advanceUntilIdle()
        assertEquals(1, w.drafter.asks.size)

        // The person reads the draft in Engram and taps Send: ATOM sends it itself, before the model's first call.
        w.runs.script = listOf(say("Sent your wish to Sam on WhatsApp."))
        val act = AgentLink.act(birthday(""","preparedId":"$preparedId","draft":"Happy birthday, Sam! Have a lovely year ahead.","confirmed":true"""))
        val acted = w.desk.act(act)
        assertEquals(AgentLink.STARTED, acted.status)
        assertEquals("ATOM is sending your message to Sam on Whatsapp. It asks you before anything else.", acted.message)
        assertEquals(listOf(Triple("+91 98765 43210", "Happy birthday, Sam! Have a lovely year ahead.", "whatsapp")), w.phone.sent)
        assertTrue(w.runs.jobs.single().gate.approvedSent)
        assertTrue(w.person.asked.isEmpty(), "the tap in Engram was the approval: ${w.person.asked}")
        val prompt = w.runs.jobs.single().prompt
        assertTrue("send_message (app: whatsapp)" in prompt && "number +91 98765 43210" in prompt, prompt)
        assertEquals(AgentLink.DONE to "Sent your wish to Sam on WhatsApp.", w.desk.status(acted.taskId!!).pair())

        // A second tap, another device or a retry: the same task, nothing sent twice.
        val again = w.desk.act(act)
        assertEquals(AgentLink.STARTED to acted.taskId, again.status to again.taskId)
        assertEquals("ATOM already started this. Sent your wish to Sam on WhatsApp.", again.message)
        assertEquals(1, w.runs.jobs.size)
        assertEquals(1, w.phone.sent.size)
    }

    @Test fun aChangedDraftIsTheTextSent() = runTest {
        val w = world(person = Person { false }, draft = "Summary: A wish.\nDraft:\nHappy birthday, Sam! Have a lovely year.")
        val preparedId = w.desk.prepare(AgentLink.prepare(birthday()))
        advanceUntilIdle()
        // The person changed the text in Engram before tapping Send.
        w.runs.script = listOf(say("Sent your wish to Sam."))
        val acted = w.desk.act(AgentLink.act(birthday(""","preparedId":"$preparedId","draft":"Happy birthday Sam, see you Sunday!","confirmed":true""")))
        assertEquals(AgentLink.STARTED, acted.status)
        assertEquals(listOf("Happy birthday Sam, see you Sunday!"), w.phone.sent.map { it.second }, "only the text the person saw went out")
        assertTrue(w.person.asked.isEmpty())
        assertFalse("Have a lovely year" in w.runs.jobs.single().prompt, "the old draft is not the person's words")
        // The old draft was never approved: sending it asks.
        val approval = assertNotNull(w.runs.jobs.single().gate.approval)
        assertNotNull(AgentLink.mustAsk("send_message", obj("""{"to":"Sam","text":"Happy birthday, Sam! Have a lovely year.","app":"whatsapp"}"""), approval))
        assertEquals(AgentLink.DONE, w.desk.status(acted.taskId!!).status)
    }

    @Test fun aRefusedContactGetsNothingAndTheStatusSaysSo() = runTest {
        val w = world(person = Person { false })
        // After the approved wish went to Sam, the model also reaches for someone else; the person says no.
        w.runs.script = listOf(
            call("send_message", """{"to":"Sam's mum","text":"Happy birthday, Sam!","app":"whatsapp"}"""),
            say("Sent the wish to Sam; I did not message anyone else."),
        )
        val acted = w.desk.act(AgentLink.act(birthday(""","draft":"Happy birthday, Sam!","confirmed":true""")))
        assertEquals(listOf("+91 98765 43210"), w.phone.sent.map { it.first }, "someone the person did not approve gets nothing")
        assertEquals(listOf("Send to Sam's mum on Whatsapp: \"Happy birthday, Sam!\""), w.person.asked)
        val (status, message) = w.desk.status(acted.taskId!!)
        assertEquals(AgentLink.DONE, status)
        assertTrue(message.startsWith("You said no to \"Send to Sam's mum on Whatsapp: \"Happy birthday, Sam!\"\", so ATOM did not do it."), message)
    }

    @Test fun anotherAppThanTheOneShownAsks() = runTest {
        val w = world(person = Person { false })
        w.runs.script = listOf(call("send_message", """{"to":"Sam","text":"Happy birthday, Sam!","app":"sms"}"""), say("Sent on WhatsApp."))
        w.desk.act(AgentLink.act(birthday(""","draft":"Happy birthday, Sam!","confirmed":true""")))
        assertEquals(listOf("whatsapp"), w.phone.sent.map { it.third }, "the person approved WhatsApp, not a text message")
        assertEquals(1, w.person.asked.size)
    }

    @Test fun theApprovedMessageIsSentOnceAndAStatusNeverClaimsAnUnsentOne() {
        val a = AgentLink.act(birthday(""","draft":"Happy birthday, Sam!","confirmed":true"""))
        val gate = LinkGate(AgentLink.approval(a, a.draft), a.work.signal, a.work.id)
        val step = assertNotNull(gate.firstSend(emptySet()))
        assertEquals("send_message", step.steps.single().first.name)
        assertNull(gate.firstSend(emptySet()), "a follow-up turn in the same chat does not send it again")
        assertEquals(
            AgentLink.FAILED to "ATOM did not send the message. Open the chat in ATOM to send it.",
            AgentDesk.Live(false, null, "Completed", "Sent!", null, unsent = true).status(),
        )
        // Tool syntax a small model wrote out as text never reaches the person.
        assertEquals(
            AgentLink.DONE to "Here it is: \"Happy birthday, Sam!\"",
            AgentDesk.Live(false, null, "Completed", "Here it is: \"Happy birthday, Sam!\" <tool_response> Verified ...", null).status(),
        )
    }

    @Test fun anExpiredPreparationIsNeverSentWithoutAsking() = runTest {
        val w = world(draft = "Summary: A wish.\nDraft:\nHappy birthday, Sam!")
        val preparedId = w.desk.prepare(AgentLink.prepare(birthday()))
        advanceUntilIdle()
        clock += 49 * AgentLink.HOUR_MS
        assertEquals(AgentLink.EXPIRED, w.desk.prepared(preparedId).status)
        w.runs.script = listOf(call("send_message", """{"to":"Sam","text":"Happy birthday Sam!","app":"whatsapp"}"""), say("Sent."))
        // Engram still had the nudge and the person tapped Send without a draft of its own.
        val acted = w.desk.act(AgentLink.act(birthday(""","preparedId":"$preparedId","confirmed":true""")))
        assertEquals(AgentLink.STARTED, acted.status)
        assertTrue("had expired" in acted.message && "shows it to you first" in acted.message, acted.message)
        assertNull(w.runs.jobs.single().gate.approval, "nothing counts as approved")
        assertEquals(1, w.person.asked.size, "the new text was shown before sending")
        assertEquals(1, w.phone.sent.size)
        // A new preparation for the same nudge is made, not the expired one handed back.
        val fresh = w.desk.prepare(AgentLink.prepare(birthday()))
        assertTrue(fresh != preparedId)
    }

    // ------------------------------------------------------------------ Travel: check-in at the right time

    private fun trip(opensIn: Long, leavesIn: Long) = obj(
        """{"id":"n_trip_pnq","kind":"trip","title":"Flight to Pune","instruction":"Check the person in for the flight.",""" +
            """"signal":{"kind":"trip","title":"Flight to Pune","at":${clock + leavesIn},"place":"Pune",""" +
            """"details":{"mode":"flight","number":"6E-512","pnr":"X7K2LM","carrier":"IndiGo","from":"BLR","to":"PNQ","checkinOpensAt":${clock + opensIn}}}}""",
    )

    @Test fun travelCheckInWaitsForItsTimeUsesTheAirlinesOwnSiteAndAsksBeforePaying() = runTest {
        val w = world(person = Person { !it.startsWith("Open a payment link") }, draft = "Summary: Your flight.\nDraft:\nIndiGo 6E-512, BLR to PNQ.")
        // Prepared as a brief, never as a message to anyone.
        w.desk.prepare(AgentLink.prepare(trip(2 * AgentLink.HOUR_MS, 26 * AgentLink.HOUR_MS)))
        advanceUntilIdle()
        val asked = w.drafter.asks.single().instructions
        assertTrue("a brief of at most 4 short lines" in asked && "when check-in opens" in asked && "ready to send" !in asked, asked)

        val early = w.desk.act(AgentLink.act(trip(2 * AgentLink.HOUR_MS, 26 * AgentLink.HOUR_MS)))
        assertEquals(AgentLink.FAILED, early.status)
        assertTrue(early.message.startsWith("Check-in for IndiGo 6E-512 opens ") && early.message.endsWith("Tap again then."), early.message)
        assertEquals(clock + 2 * AgentLink.HOUR_MS, early.retryAt, "Engram is told when to ask again")
        assertTrue(w.runs.jobs.isEmpty(), "nothing starts before check-in opens")

        clock += 2 * AgentLink.HOUR_MS
        w.runs.script = listOf(
            call("open_url", """{"url":"https://www.goindigo.in/web-check-in.html"}"""),
            call("open_url", """{"url":"https://www.goindigo.in/payment/seat-selection"}"""),
            say("Checked in for 6E-512. I stopped before the paid seat."),
        )
        val acted = w.desk.act(AgentLink.act(trip(0, 24 * AgentLink.HOUR_MS)))
        assertEquals(AgentLink.STARTED, acted.status, "the same nudge, tapped again once check-in is open")
        assertEquals("ATOM is starting your check-in. It asks you before any payment or paid extra.", acted.message)
        assertEquals(listOf("https://www.goindigo.in/web-check-in.html"), w.phone.opened)
        assertEquals(listOf("Open a payment link: https://www.goindigo.in/payment/seat-selection"), w.person.asked)
        val (status, message) = w.desk.status(acted.taskId!!)
        assertEquals(AgentLink.DONE, status)
        assertTrue(message.startsWith("You said no to \"Open a payment link\", so ATOM did not do it.") && message.endsWith("I stopped before the paid seat."), message)
        assertFalse("https" in message || "goindigo.in" in message, "the status is plain text, without links: $message")
        assertNull(w.desk.status(acted.taskId!!).retryAt, "a check-in that was open has nothing to wait for")
    }

    @Test fun aFlightThatLeftHasNothingToCheckIn() = runTest {
        val w = world()
        val late = w.desk.act(AgentLink.act(trip(-30 * AgentLink.HOUR_MS, -AgentLink.HOUR_MS)))
        assertEquals(AgentLink.FAILED to "IndiGo 6E-512 has already left, so there is nothing to check in.", late.status to late.message)
        assertNull(late.retryAt, "there is no window to wait for")
        assertTrue(w.runs.jobs.isEmpty())
    }

    @Test fun aCheckInStartedJustBeforeItOpensSaysWhenToTryAgainIfItStopsShort() = runTest {
        val w = world()
        // Inside the last minute before check-in opens the task starts; the airline's site is not open yet and the run
        // stops short, so the status carries when it opens.
        w.runs.script = listOf(call("calendar_search", "{}"))
        val acted = w.desk.act(AgentLink.act(trip(30_000L, 24 * AgentLink.HOUR_MS)))
        assertEquals(AgentLink.STARTED, acted.status)
        assertNull(acted.retryAt)
        val stated = w.desk.status(acted.taskId!!)
        assertEquals(AgentLink.FAILED, stated.status)
        assertEquals(clock + 30_000L, stated.retryAt)
        clock += 60_000L
        assertNull(w.desk.status(acted.taskId!!).retryAt, "once the window is open there is nothing to wait for")
    }

    // ------------------------------------------------------------------ Exactly one person, and send or read

    private fun wish(people: String, confirmed: Boolean = true) = obj(
        """{"id":"n_bday_x","kind":"birthday","title":"A birthday","instruction":"Write a short birthday wish.",""" +
            """"signal":{"kind":"birthday","people":[$people]},"draft":"Happy birthday!","confirmed":$confirmed}""",
    )

    @Test fun aConfirmedSendGoesToExactlyOnePersonOrNobody() = runTest {
        val w = world()
        w.runs.script = listOf(say("Sent."))
        val asha = """{"name":"Asha","phone":"+91 90000 11111"}"""
        // Two people: not the first, not both. Nothing starts and Engram is told why in plain words.
        val two = w.desk.act(AgentLink.act(wish("$sam,$asha")))
        assertEquals(AgentLink.Acted(AgentLink.FAILED, null, AgentLink.NO_SINGLE_PERSON), two)
        // Nobody named: the same.
        assertEquals(AgentLink.FAILED, w.desk.act(AgentLink.act(wish(""))).status)
        assertTrue(w.runs.jobs.isEmpty() && w.phone.sent.isEmpty() && w.person.asked.isEmpty())
        // The same person listed twice is two entries, not one recipient: the same answer.
        assertEquals(AgentLink.FAILED, w.desk.act(AgentLink.act(wish("$sam,$sam"))).status)
        assertTrue(w.runs.jobs.isEmpty() && w.phone.sent.isEmpty() && w.person.asked.isEmpty())
        // None of these used up the nudge id: the same nudge with its one person starts.
        val once = w.desk.act(AgentLink.act(wish(sam)))
        assertEquals(AgentLink.STARTED, once.status)
        assertEquals(listOf("+91 98765 43210"), w.phone.sent.map { it.first })
        // Not confirmed: nothing is sent on its own, so the work may start, and it asks first.
        val w2 = world(person = Person { false })
        w2.runs.script = listOf(call("send_message", """{"to":"Sam","text":"Happy birthday!"}"""), say("I did not send it."))
        val open = w2.desk.act(AgentLink.act(wish("$sam,$asha", confirmed = false)))
        assertEquals(AgentLink.STARTED, open.status)
        assertTrue(w2.phone.sent.isEmpty())
        assertEquals(1, w2.person.asked.size)
    }

    @Test fun thePreparationSaysWhetherItIsSentOrRead() = runTest {
        val w = world()
        suspend fun actionOf(work: JsonObject): String? {
            val id = w.desk.prepare(AgentLink.prepare(work))
            advanceUntilIdle()
            return w.desk.prepared(id).action
        }
        assertEquals(AgentLink.SEND, actionOf(birthday()))
        assertEquals(AgentLink.READ, actionOf(trip(2 * AgentLink.HOUR_MS, 26 * AgentLink.HOUR_MS)))
        val todo = """{"id":"n_todo_%s","kind":"todo","title":"Send the deck","instruction":"Help with the to-do.","signal":{"kind":"todo"%s}}"""
        assertEquals(AgentLink.READ, actionOf(obj(todo.format("a", ""))), "a to-do with nobody named is read")
        assertEquals(AgentLink.SEND, actionOf(obj(todo.format("b", ""","people":[{"name":"Asha"}]"""))), "a to-do for someone is a message")
        assertEquals(AgentLink.READ, actionOf(obj(todo.format("c", ""","people":[{"name":"Asha"},{"name":"Ravi"}]"""))), "a send needs exactly one person")
        assertEquals(AgentLink.READ, actionOf(obj("""{"id":"n_b0","kind":"birthday","title":"A birthday","instruction":"Wish.","signal":{"people":[]}}""")))
        val event = """{"id":"n_ev","kind":"event","title":"Standup","instruction":"Brief.","signal":{"people":[{"name":"Asha"}]}}"""
        assertEquals(AgentLink.READ, actionOf(obj(event)), "a brief is read, even with people in it")
    }

    @Test fun aPreparationMarkedReadIsNeverSentAndOldOnesFallBackToTheKind() = runTest {
        fun kept(id: String, action: String?) = AgentLink.Prepared(
            id = id, caller = "engram", workId = "n_bday_sam", kind = "birthday", title = "Sam's birthday", status = AgentLink.READY,
            summary = "A wish.", draft = "Happy birthday, Sam!", createdAt = clock, expiresAt = clock + AgentLink.PREPARED_TTL_MS, action = action,
        )
        val w = world(person = Person { false })
        w.store.state = w.store.state.copy(prepared = listOf(kept("p-read", AgentLink.READ)))
        w.runs.script = listOf(call("send_message", """{"to":"Sam","text":"Happy birthday, Sam!","app":"whatsapp"}"""), say("Not sent."))
        val read = w.desk.act(AgentLink.act(birthday(""","preparedId":"p-read","draft":"Happy birthday, Sam!","confirmed":true""")))
        assertEquals(AgentLink.STARTED, read.status)
        assertNull(w.runs.jobs.single().gate.approval, "a read is never sent on a tap")
        assertTrue(w.phone.sent.isEmpty())
        assertEquals(1, w.person.asked.size)
        // A preparation kept before the field: the kind decides, and a birthday wish is a message.
        val w2 = world()
        w2.store.state = w2.store.state.copy(prepared = listOf(kept("p-old", null)))
        w2.runs.script = listOf(say("Sent."))
        w2.desk.act(AgentLink.act(birthday(""","preparedId":"p-old","draft":"Happy birthday, Sam!","confirmed":true""")))
        assertEquals(listOf("Happy birthday, Sam!"), w2.phone.sent.map { it.second })
    }

    @Test fun withoutAnAppNamedTheTapApprovesTheTextAndThePersonAndThePersonPicksTheApp() = runTest {
        val w = world()
        val noApp = """{"name":"Sam","phone":"+91 98765 43210"}"""
        w.runs.script = listOf(call("send_message", """{"to":"+91 98765 43210","text":"Happy birthday!","app":"sms"}"""), say("Sent by SMS."))
        val acted = w.desk.act(AgentLink.act(wish(noApp)))
        assertEquals("ATOM asks you which app to send your message to Sam in, then sends it.", acted.message)
        val gate = w.runs.jobs.single().gate
        assertNull(assertNotNull(gate.approval).app)
        assertTrue("never pick one yourself" in w.runs.jobs.single().prompt)
        // ATOM did not send it on its own; the send asked, naming the app, and went once the person said yes.
        assertEquals(listOf("Send to +91 98765 43210 by SMS: \"Happy birthday!\""), w.person.asked)
        assertEquals(listOf(Triple("+91 98765 43210", "Happy birthday!", "sms")), w.phone.sent)
        assertEquals(AgentLink.DONE to "Sent by SMS.", w.desk.status(acted.taskId!!).pair(), "the approved message went out")
    }

    @Test fun anActionValueAtomDoesNotKnowIsRead() = runTest {
        val w = world(person = Person { false })
        w.store.state = w.store.state.copy(
            prepared = listOf(
                AgentLink.Prepared(
                    id = "p-x", caller = "engram", workId = "n_bday_sam", kind = "birthday", title = "Sam's birthday", status = AgentLink.READY,
                    draft = "Happy birthday, Sam!", createdAt = clock, expiresAt = clock + AgentLink.PREPARED_TTL_MS, action = "share",
                ),
            ),
        )
        w.runs.script = listOf(call("send_message", """{"to":"Sam","text":"Happy birthday, Sam!","app":"whatsapp"}"""), say("Not sent."))
        w.desk.act(AgentLink.act(birthday(""","preparedId":"p-x","draft":"Happy birthday, Sam!","confirmed":true""")))
        assertNull(w.runs.jobs.single().gate.approval)
        assertTrue(w.phone.sent.isEmpty())
    }

    @Test fun whatEngramShowsIsPlainText() = runTest {
        val w = world(draft = "**Summary:** A wish for [Sam](https://wa.me/919876543210).\n**Draft:**\n**Happy birthday, Sam!** See https://example.com/card.")
        val id = w.desk.prepare(AgentLink.prepare(birthday()))
        advanceUntilIdle()
        val view = w.desk.prepared(id)
        assertEquals("A wish for Sam.", view.summary)
        assertEquals("Happy birthday, Sam! See.", view.draft)
        w.runs.script = listOf(say("## Done\n- **Sent** your wish to Sam: https://wa.me/919876543210"))
        val acted = w.desk.act(AgentLink.act(birthday(""","preparedId":"$id","confirmed":true""")))
        assertEquals(listOf("Happy birthday, Sam! See."), w.phone.sent.map { it.second }, "what was shown is what went")
        assertEquals(AgentLink.DONE to "Done. Sent your wish to Sam", w.desk.status(acted.taskId!!).pair())
    }

    // ------------------------------------------------------------------ Free time: a slot, and a meeting with others

    @Test fun freeTimeBooksTheSlotAndInvitesOnlyAfterAsking() = runTest {
        val w = world()
        w.runs.script = listOf(
            call("calendar_search", """{"query":"tomorrow"}"""),
            call("calendar_create", """{"title":"Coffee with Asha","start":"2026-12-24T15:00","duration_min":60}"""),
            call("send_message", """{"to":"Asha","text":"Free for coffee tomorrow at 3?"}"""),
            say("Added coffee with Asha tomorrow at 15:00 and asked her."),
        )
        val free = obj(
            """{"id":"n_free_thu","kind":"free","title":"Free tomorrow afternoon","instruction":"Suggest a use for the free time.",""" +
                """"signal":{"kind":"free","title":"Free tomorrow afternoon","people":[{"name":"Asha"}]}}""",
        )
        val acted = w.desk.act(AgentLink.act(free))
        assertEquals("ATOM is finding a time in your calendar. It asks you before inviting anyone.", acted.message)
        val prompt = w.runs.jobs.single().prompt
        assertTrue("calendar_search" in prompt && "calendar_create" in prompt, "the right tools are named: $prompt")
        assertEquals(listOf("Coffee with Asha"), w.phone.created, "the slot itself is the person's own calendar")
        assertEquals(listOf("Send to Asha: \"Free for coffee tomorrow at 3?\""), w.person.asked, "inviting someone asks")
        assertEquals(1, w.phone.sent.size)
        assertEquals(AgentLink.DONE to "Added coffee with Asha tomorrow at 15:00 and asked her.", w.desk.status(acted.taskId!!).pair())
    }

    // ------------------------------------------------------------------ A brief before something

    @Test fun aBriefIsReadNeverSent() = runTest {
        val w = world(person = Person { false }, draft = "Summary: Your 10:00.\nDraft:\nStandup at 10:00 in Room 4 with Asha.\nBring the slides.")
        val event = obj(
            """{"id":"n_ev_standup","kind":"event","title":"Standup","instruction":"Brief the person before the meeting.",""" +
                """"signal":{"kind":"event","title":"Standup","place":"Room 4","people":[{"name":"Asha","phone":"+91 90000 11111"}]}}""",
        )
        val preparedId = w.desk.prepare(AgentLink.prepare(event))
        advanceUntilIdle()
        val asked = w.drafter.asks.single().instructions
        assertTrue("a brief of at most 4 short lines" in asked && "who is there" in asked && "ready to send" !in asked, asked)
        val brief = assertNotNull(w.desk.prepared(preparedId).draft)
        // Even "confirmed" with the brief as the draft, a brief is never sent to the people in it.
        w.runs.script = listOf(call("send_message", """{"to":"Asha","text":"${brief.replace("\n", "\\n")}"}"""), say(brief))
        val acted = w.desk.act(AgentLink.act(obj(event.toString().dropLast(1) + ""","preparedId":"$preparedId","confirmed":true}""")))
        assertEquals("ATOM is putting your brief together. Nothing is sent or changed.", acted.message)
        assertNull(w.runs.jobs.single().gate.approval)
        assertTrue(w.phone.sent.isEmpty())
        assertEquals(1, w.person.asked.size)
    }

    // ------------------------------------------------------------------ Money and deletion

    @Test fun moneyAndDeletionAlwaysAskFirst() = runTest {
        val w = world(person = Person { false })
        w.runs.script = listOf(
            call("calendar_delete", """{"event_id":"42"}"""),
            call("open_url", """{"url":"upi://pay?pa=shop@bank&am=499"}"""),
            call("phone_call", """{"to":"Sam"}"""),
            say("I stopped: nothing was deleted, paid or called."),
        )
        val todo = obj(
            """{"id":"n_todo_1","kind":"todo","title":"Clear old reminders","instruction":"Help with the to-do.",""" +
                """"signal":{"kind":"todo","title":"Clear old reminders"}}""",
        )
        val acted = w.desk.act(AgentLink.act(todo))
        assertEquals("ATOM is on it. It asks you before anything is sent, booked, paid or deleted.", acted.message)
        assertTrue(w.phone.deleted.isEmpty() && w.phone.opened.isEmpty() && w.phone.called.isEmpty())
        assertEquals(3, w.person.asked.size, w.person.asked.toString())
        assertEquals("Delete (calendar delete): event_id: 42", w.person.asked[0])
        assertTrue(w.person.asked[1].startsWith("Open a payment link: upi://pay"))
        assertEquals("Call Sam", w.person.asked[2])
        assertEquals(AgentLink.CANCELLED, w.desk.status(acted.taskId!!).status, "nothing at all was done")
    }

    // ------------------------------------------------------------------ Failures in plain words

    @Test fun failuresComeBackInPlainWordsWithWhatToDo() = runTest {
        val w = world()
        w.runs.startFails = true
        val acted = w.desk.act(AgentLink.act(birthday()))
        assertEquals(AgentLink.Acted(AgentLink.FAILED, null, AgentLink.COULD_NOT_START), acted)
        // A task that could not start is not kept: the next tap tries again.
        w.runs.startFails = false
        assertEquals(AgentLink.STARTED, w.desk.act(AgentLink.act(birthday())).status)
        assertEquals(AgentLink.UNKNOWN to AgentLink.NO_TASK, w.desk.status("t-none").pair())
        assertEquals(
            "There was no internet connection. Try again when the phone is online.",
            AgentDesk.Live(false, null, "Failed", null, "java.net.UnknownHostException: Unable to resolve host \"api.x\"").status().second,
        )
        assertEquals(
            "The AI model's key was not accepted. Check the model in ATOM's settings, then try again.",
            AgentLink.plainError("HTTP 401: {\"error\":\"invalid api key\"}"),
        )
        assertEquals("Something went wrong. Open ATOM to see what happened and try again.", AgentLink.plainError("java.lang.IllegalStateException at a.b.C"))
        assertEquals("The phone is locked. Open ATOM to see what happened and try again.", AgentLink.plainError("The phone is locked"))
        assertEquals(
            "Waiting for your OK in ATOM: Send to Sam: \"Hi\"",
            AgentDesk.Live(true, "Send to Sam: \"Hi\"", null, null, null).status().second,
        )
    }

    @Test fun eachAppHasItsOwnDrafts() = runTest {
        val w = world()
        val preparedId = w.desk.prepare(AgentLink.prepare(birthday()))
        advanceUntilIdle()
        val other = AgentDesk("other.app", w.store, w.runs, w.drafter, this, Mutex(), token = { "x" }, now = { clock })
        assertEquals(AgentLink.EXPIRED, other.prepared(preparedId).status, "another app cannot read Engram's draft")
    }
}
