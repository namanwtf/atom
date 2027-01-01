package atom.device.tools

import atom.core.guide.GuideBox
import atom.core.guide.GuideCheck
import atom.core.guide.GuideEnd
import atom.core.guide.GuideGate
import atom.core.tool.OneTimeCodes
import atom.core.tool.Risk
import atom.core.tool.Tool
import atom.core.tool.ToolResult
import atom.core.tool.optInt
import atom.core.tool.optString
import atom.core.tool.schema
import atom.device.Accessibility
import atom.device.GuideWatch
import atom.device.screen.UiController
import atom.device.screen.UiError
import atom.ui.feature.GuideMarks
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withTimeoutOrNull

/**
 * "Show me how": rings one element on the real screen with a short step to say, and waits until the user taps it
 * themselves (or the screen moves on, or they speak). ATOM taps nothing. The result carries the new screen, so the
 * model can give the next step. Read-only for the phone: it only draws and listens.
 */
internal object GuideTool {
    private const val DEFAULT_WAIT_S = 90
    private const val MAX_WAIT_S = 180

    /** After the user's tap, the screen gets this long to start drawing the next page before it is read. */
    private const val AFTER_TAP_MS = 150L

    private const val OWN_APP = "Nothing was shown: ATOM's own screen is in front, so there is nothing to point at yet. Open " +
        "the app the steps are in with open_app first (Settings for a phone setting), call read_screen, then guide_step " +
        "with the id of the element to tap."

    private val SCROLL = Regex("""^(?:now\s+|then\s+|next,?\s+)?(?:scroll|swipe)\b""", RegexOption.IGNORE_CASE)

    private val TAP_WORDS = Regex("""^(?:now\s+|then\s+|next,?\s+)?(?:tap|press|click|select|choose|open|hit)\s+(?:on\s+)?(?:the\s+)?""", RegexOption.IGNORE_CASE)

    /** Whether a step asks the user to scroll ("Scroll down a little"). */
    internal fun isScroll(say: String): Boolean = SCROLL.containsMatchIn(say.trim())

    /** The element a step names ("Tap Dark theme" -> "Dark theme"), or null when the step is not a plain tap. */
    internal fun named(say: String): String? {
        val m = TAP_WORDS.find(say.trim()) ?: return null
        val name = say.trim().substring(m.range.last + 1).trim().trim('"', '“', '”', '.', '!').trim()
            .replace(Regex("""\s+(?:button|option|tab|switch|toggle|item)$""", RegexOption.IGNORE_CASE), "")
        return name.takeIf { it.isNotEmpty() && it.length <= 40 && it.split(' ').size <= 5 }
    }

    fun create(): Tool = UiTools.ScreenTool(
        SimpleTool(
            name = GuideGate.TOOL,
            description = "Show-me mode: ring ONE element on the user's screen and say one short step (\"Tap Display\"), " +
                "then wait until the user taps it themselves. ATOM taps nothing. Use it when the user wants to be shown " +
                "how, not to have it done. Give the element's id from the latest read_screen; leave id out for a step " +
                "with nothing to ring (\"Scroll down a little\"). The result says how the step ended and shows the new " +
                "screen with fresh ids for the next step.",
            risk = Risk.Read,
            parameters = schema {
                string("say", "The step, short and plain, said and shown on screen: \"Tap Display\".", required = true)
                string("id", "The element to ring, from the latest read_screen (n1, n2...). Leave out for a step with nothing to ring.")
                integer("wait_s", "How long to wait for the user, in seconds. Default $DEFAULT_WAIT_S, at most $MAX_WAIT_S.")
            },
            usesPhoneUi = true,
            timeoutMs = (MAX_WAIT_S + 20) * 1_000L,
        ) { args, ctx ->
            val say = args.optString("say")?.trim().orEmpty().ifEmpty { return@SimpleTool ToolResult.error("Give the step to say in 'say'.") }
            val id = args.optString("id")?.trim()?.takeIf { it.isNotEmpty() }
            val waitS = (args.optInt("wait_s") ?: DEFAULT_WAIT_S).coerceIn(5, MAX_WAIT_S)
            val chars = ctx.limits.screenTreeChars
            UiController.tool { svc ->
                // ATOM's own chat in front: there is nothing of the app to point at yet.
                if (UiController.frontOf(svc).first == svc.packageName) {
                    return@tool ToolResult.error(OWN_APP)
                }
                // The element the step names ("Tap Dark theme"), when it is on the screen now.
                suspend fun byName(): UiController.Spot? {
                    val name = named(say) ?: return null
                    return try {
                        UiController.spotOf(svc, name)
                    } catch (_: UiError) {
                        null
                    }
                }
                val spot = when {
                    // A scroll step rings nothing: the user's own scroll ends it.
                    isScroll(say) -> null
                    id == null -> byName()
                    else -> try {
                        UiController.spotOf(svc, id)
                    } catch (e: UiError) {
                        // An old or wrong id: the element the step names still counts, else nothing is shown.
                        byName() ?: return@tool ToolResult.error((e.message ?: "Unknown element.") + " Nothing was shown to the user.")
                    }
                }
                val screen = spot?.screen ?: UiController.screenBox(svc)
                val (pkg, title) = if (spot != null) spot.pkg to spot.title else UiController.frontOf(svc)
                val target = GuideCheck.Target(
                    spot?.box?.let { GuideBox(it.left, it.top, it.right, it.bottom) },
                    spot?.label,
                    pkg,
                    title,
                )
                val step = GuideMarks.nextStep(ctx.taskId)
                val box = spot?.box
                val (mark, interrupted) = GuideMarks.show(box?.left ?: 0, box?.top ?: 0, box?.right ?: 0, box?.bottom ?: 0, say, step, spot?.label)
                val done = CompletableDeferred<GuideEnd>()
                val whole = GuideBox(screen.left, screen.top, screen.right, screen.bottom)
                GuideWatch.start { event -> GuideCheck.done(target, event, whole)?.let { done.complete(it) } }
                var said: String? = null
                var endedAt = 0L
                var ended: GuideEnd? = null
                try {
                    ended = withTimeoutOrNull(waitS * 1_000L) {
                        select<GuideEnd> {
                            done.onAwait { it }
                            interrupted.onAwait { words ->
                                said = words
                                GuideEnd.Interrupted
                            }
                        }
                    } ?: GuideEnd.TimedOut
                } finally {
                    endedAt = android.os.SystemClock.elapsedRealtime()
                    GuideWatch.stop()
                    GuideMarks.clear(
                        mark,
                        when (ended) {
                            GuideEnd.Tapped -> "tapped"
                            GuideEnd.Moved -> "moved"
                            GuideEnd.Interrupted -> "interrupted"
                            GuideEnd.TimedOut -> "timed out"
                            null -> "stopped"
                        },
                    )
                }
                val end: GuideEnd = ended
                val now = if (end == GuideEnd.Tapped || end == GuideEnd.Moved) {
                    delay(AFTER_TAP_MS)
                    Accessibility.settle.awaitSettle()
                    runCatching { OneTimeCodes.hide(UiController.read(svc, chars)) }.getOrNull()
                } else {
                    null
                }
                GuideMarks.lastHandOffMs = android.os.SystemClock.elapsedRealtime() - endedAt
                ToolResult.ok(GuideCheck.resultText(end, step, spot?.label ?: say, now, waitS, said))
            }
        },
    )
}
