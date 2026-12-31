package atom.app.link

import android.content.Context
import atom.core.llm.ToolSpec
import atom.core.tool.Risk
import atom.core.tool.Tool
import atom.core.tool.ToolContext
import atom.core.tool.ToolResult
import atom.core.tool.optInt
import atom.core.tool.optString
import atom.core.tool.schema
import atom.core.tool.string
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * The agent's tools over Engram's memory: search a page at a time, read one item whole, save a note. What they read is
 * private (it leaves saved chats and gates sending data off the phone) and framed as data, since Engram holds messages
 * and screenshots others wrote next to the user's own notes.
 */
internal object EngramTools {
    const val SEARCH = "engram_search"
    const val GET = "engram_get"
    const val SAVE = "engram_save"
    const val REMEMBER = "engram_remember"
    const val UPCOMING = "engram_upcoming"
    const val ROUTINES = "engram_routines"

    private const val DAY_MS = 86_400_000L

    fun create(context: Context): List<Tool> {
        val app = context.applicationContext
        return listOf(search(app), get(app), upcoming(app), routines(app), save(app), remember(app))
    }

    private fun tool(spec: ToolSpec, risk: Risk, body: suspend (JsonObject, ToolContext) -> ToolResult): Tool = object : Tool {
        override val spec = spec
        override val risk = risk
        override val timeoutMs: Long = 150_000L // room for the person to answer Engram's approval screen
        override suspend fun run(args: JsonObject, ctx: ToolContext) = body(args, ctx)
    }

    private fun search(app: Context) = tool(
        ToolSpec(
            name = SEARCH,
            description = "Search what the user saved and saw, kept in the Engram app: notes, screenshots, saved posts and " +
                "pages, messages, voice notes, photos, events, people. Use a few key words (a name, a place, a topic). " +
                "Returns a short page; read one item whole with $GET. Ask only for what the request needs.",
            parameters = schema {
                string("query", "Key words to look for. Empty lists the newest items.", required = true)
                string("kinds", "Only these kinds, comma separated: ${EngramMemory.KINDS.joinToString()}.")
                integer("since_days", "Only items from the last this many days.")
                integer("limit", "Items per page (default ${EngramMemory.DEFAULT_LIMIT}, max ${EngramMemory.MAX_LIMIT}).")
                string("cursor", "The cursor a previous page gave, to read the next page of the same search.")
            },
        ),
        Risk.Read,
    ) { args, _ ->
        val query = args.optString("query").orEmpty().trim()
        val kinds = args.optString("kinds").orEmpty().split(',').map { it.trim().lowercase() }.filter { it in EngramMemory.KINDS }
        val since = args.optInt("since_days")?.takeIf { it > 0 }?.let { System.currentTimeMillis() - it * DAY_MS }
        val limit = (args.optInt("limit") ?: EngramMemory.DEFAULT_LIMIT).coerceIn(1, EngramMemory.MAX_LIMIT)
        val cursor = args.optString("cursor")?.takeIf { it.isNotBlank() }
        when (val r = EngramClient.ask(app) { EngramMemory.search(it, query, limit, cursor, kinds, since) }) {
            is EngramMemory.Reply.Ok -> ToolResult(EngramMemory.describe(query, EngramMemory.page(r.result)), sensitive = true)
            is EngramMemory.Reply.Failed -> ToolResult(EngramMemory.explain(r), isError = true)
        }
    }

    private fun get(app: Context) = tool(
        ToolSpec(
            name = GET,
            description = "Read one item from Engram whole, by the id $SEARCH showed.",
            parameters = schema { string("id", "The item's id.", required = true) },
        ),
        Risk.Read,
    ) { args, _ ->
        val id = args.string("id").trim()
        when (val r = EngramClient.ask(app) { EngramMemory.get(it, id) }) {
            is EngramMemory.Reply.Ok -> {
                val item = (r.result["item"] as? JsonObject)?.let(EngramMemory::item)
                if (item == null) ToolResult("Engram gave no item for $id.", isError = true)
                else ToolResult(EngramMemory.describe(item), sensitive = true)
            }
            is EngramMemory.Reply.Failed -> ToolResult(EngramMemory.explain(r), isError = true)
        }
    }

    private fun upcoming(app: Context) = tool(
        ToolSpec(
            name = UPCOMING,
            description = "What is coming up for the user, from Engram, their memory: events, and as Engram adds them " +
                "to-dos, deadlines, trips, bookings and birthdays, soonest first. Use it for questions like 'what do I " +
                "have this week' or before planning around the user's time.",
            parameters = schema {
                integer("days", "How many days ahead from now (default ${EngramMemory.UPCOMING_DEFAULT_DAYS}, " +
                    "max ${EngramMemory.UPCOMING_MAX_DAYS}).")
                string("kinds", "Only these kinds, comma separated (event, todo, deadline, trip, booking, birthday).")
                string("cursor", "The cursor a previous page gave, to read the next page.")
            },
        ),
        Risk.Read,
    ) { args, _ ->
        val days = (args.optInt("days") ?: EngramMemory.UPCOMING_DEFAULT_DAYS).coerceIn(1, EngramMemory.UPCOMING_MAX_DAYS)
        val kinds = args.optString("kinds").orEmpty().split(',').map { it.trim().lowercase() }
            .filter { it.isNotEmpty() && it.length <= 40 }.distinct().take(10)
        val cursor = args.optString("cursor")?.takeIf { it.isNotBlank() }
        val from = System.currentTimeMillis()
        val to = from + days * DAY_MS
        when (val r = EngramClient.ask(app) {
            EngramMemory.upcoming(it, from, to, kinds, EngramMemory.UPCOMING_DEFAULT_LIMIT, cursor)
        }) {
            is EngramMemory.Reply.Ok -> ToolResult(EngramMemory.describe(EngramMemory.signals(r.result), days), sensitive = true)
            is EngramMemory.Reply.Failed ->
                if (EngramMemory.notOffered(r)) {
                    ToolResult("This Engram cannot list what is coming up yet; use $SEARCH with kinds=event instead.", isError = true)
                } else {
                    ToolResult(EngramMemory.explain(r), isError = true)
                }
        }
    }

    private fun routines(app: Context) = tool(
        ToolSpec(
            name = ROUTINES,
            description = "The user's routines, from Engram, their memory: things they do again and again at a steady time " +
                "(pay rent on the 1st, gym on Mondays, call mum on Sundays), found by counting, with when they usually " +
                "happen. Use it for questions like 'what do I usually do on Mondays' or before offering to automate " +
                "something the user does regularly.",
            parameters = schema {
                integer("since_days", "Look back this many days (default 90, max 400).")
            },
        ),
        Risk.Read,
    ) { args, _ ->
        val days = (args.optInt("since_days") ?: 90).coerceIn(1, 400)
        val since = System.currentTimeMillis() - days * DAY_MS
        when (val r = EngramClient.ask(app) { EngramMemory.patterns(it, since) }) {
            is EngramMemory.Reply.Ok -> ToolResult(EngramMemory.describeRoutines(EngramMemory.routines(r.result)), sensitive = true)
            is EngramMemory.Reply.Failed ->
                if (EngramMemory.notOffered(r)) {
                    ToolResult("This Engram cannot list routines yet; update Engram.", isError = true)
                } else {
                    ToolResult(EngramMemory.explain(r), isError = true)
                }
        }
    }

    private fun remember(app: Context) = tool(
        ToolSpec(
            name = REMEMBER,
            description = "Keep a short fact about the user in Engram, their one memory across devices and AIs: a " +
                "preference, a person in their life, where they live or work, a habit. Engram keeps when it became true " +
                "and marks an older fact it replaces as past. One fact per call, in plain words.",
            parameters = schema {
                string("fact", "The fact, one sentence.", required = true)
                string("about", "What it is about in a word or two (a person's name, 'home', 'work', 'food').")
            },
        ),
        Risk.Act,
    ) { args, _ ->
        val fact = args.string("fact").trim()
        if (fact.isEmpty()) return@tool ToolResult("No fact to keep.", isError = true)
        val about = args.optString("about")?.trim()?.takeIf { it.isNotEmpty() }
        when (val r = EngramClient.ask(app) { EngramMemory.remember(it, fact, about) }) {
            is EngramMemory.Reply.Ok -> ToolResult("Kept in Engram.")
            is EngramMemory.Reply.Failed ->
                if (EngramMemory.notOffered(r)) {
                    ToolResult("This Engram cannot keep facts yet; keep it with memory_append instead.", isError = true)
                } else {
                    ToolResult(EngramMemory.explain(r), isError = true)
                }
        }
    }

    private fun save(app: Context) = tool(
        ToolSpec(
            name = SAVE,
            description = "Save a note to the user's Engram memory, so every app and AI the user allows can find it later. " +
                "For something the user asked to remember or keep, not for short facts about the user ($REMEMBER).",
            parameters = schema {
                string("text", "What to keep, in full.", required = true)
                string("title", "A short title.")
                string("people", "Names of people it is about, comma separated.")
            },
        ),
        Risk.Act,
    ) { args, _ ->
        val text = args.string("text").trim()
        if (text.isEmpty()) return@tool ToolResult("Nothing to save.", isError = true)
        val title = args.optString("title")?.trim()?.takeIf { it.isNotEmpty() }?.take(200)
        val people = args.optString("people").orEmpty().split(',').map { it.trim() }.filter { it.isNotEmpty() }.take(20)
        when (val r = EngramClient.ask(app) { EngramMemory.capture(it, text.take(20_000), title, "note", people, null) }) {
            is EngramMemory.Reply.Ok -> when ((r.result["status"] as? JsonPrimitive)?.content) {
                "queued" -> ToolResult("Saved to Engram's inbox; it is filed when the user next unlocks Engram.")
                else -> ToolResult("Saved to Engram.")
            }
            is EngramMemory.Reply.Failed -> ToolResult(EngramMemory.explain(r), isError = true)
        }
    }
}
