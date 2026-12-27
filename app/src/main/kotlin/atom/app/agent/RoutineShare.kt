package atom.app.agent

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.util.Base64

/**
 * Learned routines shared between people: a routine goes out as an ordinary message (its steps written out, then one
 * line ATOM reads back), and a message shared to ATOM that carries such a line offers to add the routine after showing
 * every step.
 *
 * What comes back is held to the shapes ATOM writes itself ([LearnedSteps.learn]): open an app, tap a short label,
 * type the request's text, scroll, press a system key, or one of the direct tools by name. Anything else, or anything
 * too long, and the whole routine is refused, so a shared routine cannot carry instructions for the model. An added
 * routine is marked [LearnedSteps.Routine.shared]: it only guides the model, which reads the screen and checks each
 * step, and it is never run on its own. A run it guides that works saves fresh steps of the person's own.
 */
internal object RoutineShare {
    /** Starts the line ATOM reads back; the version follows the "atom-routine:". */
    const val MARK = "atom-routine:1:"

    @Serializable
    private data class Payload(
        val request: String,
        val template: String = "",
        val apps: List<String>,
        val steps: List<String>,
    )

    private val json = Json { ignoreUnknownKeys = true }

    /** What a shared routine is called: its request with blanks where the names were, so no name goes out. */
    fun request(r: LearnedSteps.Routine): String = r.template.ifBlank { LearnedSteps.title(r) }

    /** The message for [r]: [intro], the numbered steps, then the line ATOM reads back. */
    fun message(r: LearnedSteps.Routine, intro: String): String = buildString {
        append(intro).append("\n\n")
        r.steps.forEachIndexed { i, s -> append(i + 1).append(". ").append(s).append('\n') }
        append('\n').append(MARK).append(encode(r))
    }

    fun encode(r: LearnedSteps.Routine): String {
        val p = Payload(request(r).take(MAX_REQUEST), r.template.take(MAX_REQUEST), r.apps, r.steps)
        return Base64.getUrlEncoder().withoutPadding().encodeToString(json.encodeToString(Payload.serializer(), p).toByteArray())
    }

    /** True when [text] carries a shared routine's line (it may still be refused by [decode]). */
    fun carries(text: String): Boolean = text.contains(MARK)

    /** The routine shared in [text], or null when there is none or it is not one ATOM could have written. */
    fun decode(text: String, now: Long): LearnedSteps.Routine? {
        val at = text.indexOf(MARK).takeIf { it >= 0 } ?: return null
        val token = text.substring(at + MARK.length).takeWhile { it.isLetterOrDigit() || it == '-' || it == '_' }
        if (token.isEmpty() || token.length > MAX_TOKEN) return null
        val p = runCatching {
            json.decodeFromString(Payload.serializer(), String(Base64.getUrlDecoder().decode(token), Charsets.UTF_8))
        }.getOrNull() ?: return null
        val request = p.request.trim()
        if (request.isEmpty() || request.length > MAX_REQUEST || !plain(request)) return null
        val template = p.template.trim()
        if (template.length > MAX_REQUEST || !plain(template) || (template.isNotEmpty() && !BLANK.containsMatchIn(template))) return null
        val apps = p.apps.map { it.trim() }
        if (apps.isEmpty() || apps.size > MAX_APPS || apps.any { it.isEmpty() || it.length > MAX_LABEL || !plain(it) || '"' in it }) return null
        val steps = p.steps.map { it.trim() }
        if (steps.size < 2 || steps.size > MAX_STEPS || !steps.all { allowed(it, apps) }) return null
        // The first step opens an app, as every routine ATOM learns does.
        if (!steps.first().startsWith(OPEN)) return null
        return LearnedSteps.Routine(
            words = LearnedSteps.words(request),
            apps = apps,
            steps = steps,
            savedAt = now,
            request = request,
            template = template,
            shared = true,
        )
    }

    /** True when [step] is one of the shapes [LearnedSteps.learn] writes, opening only apps in [apps]. */
    internal fun allowed(step: String, apps: List<String>): Boolean {
        if (step in FIXED) return true
        if (step.startsWith(OPEN)) return step.removePrefix(OPEN) in apps
        TAP.matchEntire(step)?.let { m -> return plain(m.groupValues[1]) }
        return PRESS.matches(step)
    }

    /** One line of ordinary text: no line breaks or other control characters, no brackets that frame a hint. */
    private fun plain(s: String): Boolean = s.none { it.isISOControl() || it == '[' || it == ']' }

    private const val OPEN = "open the app "
    private val TAP = Regex("""tap "([^"]{1,40})"""")
    private val PRESS = Regex("""press [a-z_]{1,24}""")
    private val BLANK = Regex("""\{\d+\}""")
    private val FIXED = setOf(
        "tap the item named in the request",
        "type the text",
        "type the text, then press Enter",
        "scroll",
        "send it with send_message",
        "send the file with send_file",
        "call with phone_call",
        "start directions with navigate",
        "fill in the contact with add_contact",
        "write the email with compose_email",
        "share it with share_to_app",
    )
    private const val MAX_REQUEST = 160
    private const val MAX_LABEL = 40
    private const val MAX_APPS = 6
    private const val MAX_STEPS = 20
    private const val MAX_TOKEN = 8_000
}
