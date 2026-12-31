package atom.device.tools

import android.content.Context
import atom.core.tool.ApprovalRequest
import atom.core.tool.OneTimeCodes
import atom.core.tool.Risk
import atom.core.tool.Tool
import atom.core.tool.ToolArgumentException
import atom.core.tool.ToolResult
import atom.core.tool.int
import atom.core.tool.optBoolean
import atom.core.tool.optInt
import atom.core.tool.optString
import atom.core.tool.schema
import atom.core.tool.string
import atom.device.Accessibility
import atom.device.AtomAccessibilityService
import atom.device.apps.AppRules
import atom.device.screen.Box
import atom.device.screen.HangUp
import atom.device.screen.NewItem
import atom.device.screen.OwnScreen
import atom.device.screen.ScreenText
import atom.device.screen.Screenshots
import atom.device.screen.SensitiveTaps
import atom.device.screen.ShellUi
import atom.device.screen.TapArea
import atom.device.screen.TapTargets
import atom.device.screen.UiController
import atom.device.screen.UiError
import atom.device.screen.WrongItem
import kotlinx.serialization.json.JsonObject

internal class UiTools(private val context: Context) {

    private companion object {
        const val TEXT_READER_OFF = "Reading text in the screen's picture is not set up (Settings > Tools > " +
            "Read text in pictures). Use screenshot=true if the model sees images."
        const val TEXT_READ_PARTIAL = "Reading the picture stopped at its time limit, so some of its text may be " +
            "missing; read_screen with read_text again reads it once more."
        const val TEXT_READ_PASSWORD = "This screen has a password field, so its picture is not read."
    }

    fun all(): List<Tool> = listOf(readScreen(), tap(long = false), tap(long = true), typeText(), paste(), scroll(), swipe(), globalAction())
        .map { ScreenTool(it) }

    /** The screen tools wait for an unlocked screen before they run (see [atom.core.tool.PhoneScreen]). */
    internal class ScreenTool(inner: Tool) : Tool by inner {
        override val needsUnlockedScreen: Boolean get() = true
    }

    private fun readScreen() = SimpleTool(
        name = "read_screen",
        description = "Read the screen: foreground app plus an outline of visible elements, each with an id " +
            "(n1, n2…) for tap/type_text/scroll, valid until the next read_screen. Flags: click, long, edit, " +
            "scroll, checked. Password fields are never shown. Set screenshot=true only when the outline is not " +
            "enough (an icon without a label, a game, map or drawing); images are expensive. The screenshot carries " +
            "the element ids and a grid in screen pixels, so tap by id or by the grid's x,y.",
        risk = Risk.Read,
        parameters = schema {
            boolean("screenshot", "Also attach a screenshot (downscaled to 1080 px on the longest side). Default false.")
            boolean(
                "full_resolution",
                "With screenshot=true: send it at the screen's original resolution instead (sharper small text, " +
                    "image pixels = tap pixels, but much more expensive). Default false.",
            )
            boolean("marks", "With screenshot=true: draw the element ids and the pixel grid on it. Default true; false gives a clean image.")
            boolean(
                "read_text",
                "Also read the text in the screen's picture, on the phone, for text the outline misses (games, " +
                    "pictures, maps, apps that draw their own text). Cheap, works with any model; done on its own when " +
                    "the outline is nearly empty. Default false.",
            )
        },
        usesPhoneUi = true,
    ) { args, ctx ->
        // 6,000 characters for small windows; models with large windows get more of a long screen.
        val screenChars = ctx.limits.screenTreeChars
        val wantShot = args.optBoolean("screenshot") == true
        val full = args.optBoolean("full_resolution") == true
        val marks = args.optBoolean("marks") != false
        val sh = UiController.shell
        if (Accessibility.service == null && ShellUi.usable(sh)) {
            return@SimpleTool try {
                val text = OneTimeCodes.hide(ShellUi.read(context, sh!!, screenChars))
                if (wantShot) {
                    val shot = ShellUi.screenshot(context, sh, full, marks)
                    ToolResult(text + "\n" + shot.note, images = listOf(shot.image))
                } else {
                    ToolResult.ok(text)
                }
            } catch (e: UiError) {
                ToolResult.error(e.message ?: "UI dump failed. " + UiController.NOT_CONNECTED)
            }
        }
        val readText = args.optBoolean("read_text") == true
        UiController.tool { svc ->
            val text = withPictureText(svc, OneTimeCodes.hide(UiController.read(svc, screenChars)), readText)
            if (!wantShot) return@tool ToolResult.ok(text)
            try {
                val shot = Screenshots.capture(svc, full, marks)
                ToolResult(text + "\n" + shot.note, images = listOf(shot.image))
            } catch (e: UiError) {
                if (ShellUi.usable(sh)) {
                    try {
                        val shot = ShellUi.screenshot(context, sh!!, full, marks)
                        return@tool ToolResult(text + "\n" + shot.note, images = listOf(shot.image))
                    } catch (_: UiError) {
                    }
                }
                ToolResult.ok(text + "\n" + e.message)
            }
        }
    }

    /**
     * [outline] plus the text read from the screen's picture on the phone ([ScreenText]) that the outline misses:
     * when [asked], or on its own when the outline says little. App rules are checked again first, and a protected
     * screen gives nothing.
     */
    private suspend fun withPictureText(svc: AtomAccessibilityService, outline: String, asked: Boolean): String {
        val labels = UiController.lastLabelTexts()
        if (!asked && !ScreenText.outlineIsSparse(labels)) return outline
        val reader = ScreenText.reader
            ?: return if (asked) "$outline\n$TEXT_READER_OFF" else outline
        if (AppRules.hiddenOnScreen(svc) != null) return outline
        // A password field may show its text (a "show password" eye, the last typed letter): never read it.
        if (UiController.lastShowsPassword()) return if (asked) "$outline\n$TEXT_READ_PASSWORD" else outline
        val bitmap = Screenshots.bitmap(svc)
            ?: return if (asked) "$outline\nThe screen's picture could not be read (protected or unavailable)." else outline
        val lines = try {
            reader.read(bitmap)
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            null
        } finally {
            bitmap.recycle()
        }
        if (lines == null) return if (asked) "$outline\n$TEXT_READER_OFF" else outline
        // A tap on drawn text ("Pay now" in a game or web page) is checked before it happens like a tap on an element.
        TapTargets.rememberPicture(lines.map { Box(it.left, it.top, it.right, it.bottom) to it.text })
        val partial = if (reader.lastReadStoppedEarly()) "\n$TEXT_READ_PARTIAL" else ""
        val section = ScreenText.section(lines, labels)
            ?: return if (asked) "$outline\nNo other text in the screen's picture.$partial" else outline
        return outline + "\n" + OneTimeCodes.hide(section) + partial
    }

    private fun tap(long: Boolean) = SimpleTool(
        name = if (long) "long_press" else "tap",
        description = (if (long) "Long-press (press and hold)" else "Tap") +
            " an element by id from read_screen (preferred), by area (a screen region left,top,right,bottom: the best " +
            "element inside it, else its centre), or a screen point x,y in pixels only when nothing else fits. " +
            "Checks that the screen reacted; if nothing happened it tries once more another way (click action or " +
            "touch), then reports done or \"submitted, unconfirmed\".",
        risk = Risk.Act,
        parameters = schema {
            string("id", "Element id from the latest read_screen, e.g. n12.")
            integer("x", "Screen x in pixels (when no id).")
            integer("y", "Screen y in pixels (when no id).")
            string("area", "Region \"left,top,right,bottom\" in screen pixels (when no id), e.g. the bottom bar \"0,2200,1080,2400\".")
        },
        usesPhoneUi = true,
        // A plain tap that would pay, delete or post publicly asks the user first, in code (see SensitiveTaps).
        guard = if (long) null else ::sensitiveTap,
        // A delete whose confirmation names another item than the user did goes back to the model once (WrongItem).
        refuse = if (long) null else ::wrongItem,
    ) { args, _ ->
        ownApp()?.let { return@SimpleTool it }
        hangUp(args)?.let { return@SimpleTool it }
        val id = args.optString("id")
        val areaText = args.optString("area")?.takeIf { id == null && it.isNotBlank() }
        val area = areaText?.let { TapArea.parse(it) ?: throw ToolArgumentException("area must be \"left,top,right,bottom\" in pixels.") }
        val sh = UiController.shell
        if (Accessibility.service == null && ShellUi.usable(sh)) {
            val (x, y) = if (area != null) {
                val screen = ShellUi.lastScreen ?: area
                val best = TapArea.best(area, ShellUi.candidates())
                best?.let { TapArea.centre(it.box, screen) }
                    ?: TapArea.centre(area, screen)
                    ?: return@SimpleTool ToolResult.error("The area is outside the screen (${screen.width}x${screen.height}).")
            } else if (id != null) {
                val b = ShellUi.boxFor(id) ?: return@SimpleTool ToolResult.error("Unknown element id '$id'. Call read_screen again.")
                b.centerX to b.centerY
            } else {
                (args.optInt("x") ?: throw ToolArgumentException("Give id, or x and y.")) to
                    (args.optInt("y") ?: throw ToolArgumentException("Give id, or x and y."))
            }
            return@SimpleTool if (ShellUi.tap(sh!!, x, y, long)) {
                ToolResult.ok("Outcome: submitted, unconfirmed. ${if (long) "Long-pressed" else "Tapped"} ($x,$y) via shell input; accessibility is off, so call read_screen to see the result.")
            } else {
                ToolResult.error("The shell input command failed.")
            }
        }
        UiController.tool { svc ->
            if (area != null) {
                UiController.tapArea(svc, area, long)
            } else {
                UiController.tap(svc, id, args.optInt("x"), args.optInt("y"), long)
            }
        }
    }

    /** The labels a tap's [args] point at: by id (either reader), by area (anything whose centre is in it), or by coordinates. */
    private fun tapLabels(args: JsonObject): List<String> {
        val id = args.optString("id")?.takeIf { it.isNotBlank() }
        val area = args.optString("area")?.takeIf { id == null && it.isNotBlank() }?.let(TapArea::parse)
        val x = args.optInt("x")
        val y = args.optInt("y")
        return when {
            id != null -> listOfNotNull(UiController.labelOf(id) ?: TapTargets.labelOf(id))
            area != null -> TapTargets.labelsIn(area)
            x != null && y != null -> TapTargets.labelsAt(x, y)
            else -> emptyList()
        }
    }

    /**
     * A tap on a hang-up button during a task whose request does not ask to end the call is refused ([HangUp]): the
     * call the user asked for is on, and the task is done.
     */
    private suspend fun hangUp(args: JsonObject): ToolResult? {
        val words = kotlinx.coroutines.currentCoroutineContext()[atom.core.agent.RunTrust]?.userWords?.invoke() ?: return null
        val pkg = UiController.lastAppPackage().ifBlank { TapTargets.app }
        return HangUp.refusal(tapLabels(args), pkg, words)?.let { ToolResult.error(it) }
    }

    /** The note for a Delete tap on a confirmation that names an item the user's words do not ([WrongItem]). */
    private suspend fun wrongItem(args: JsonObject): String? {
        if (tapLabels(args).none { SensitiveTaps.kind(it) == SensitiveTaps.Kind.Delete }) return null
        val words = kotlinx.coroutines.currentCoroutineContext()[atom.core.agent.RunTrust]?.userWords?.invoke() ?: return null
        return WrongItem.refusal(UiController.lastLabelTexts(), words)
    }

    /** The note for typing into an existing item when the user asked for a new one by name ([NewItem]). */
    private suspend fun newItem(typed: String): String? {
        val words = kotlinx.coroutines.currentCoroutineContext()[atom.core.agent.RunTrust]?.userWords?.invoke() ?: return null
        return NewItem.refusal(UiController.lastLabelTexts(), words, typed)
    }

    /** The approval a tap on a paying, deleting or posting element needs, or null for an ordinary tap. */
    private fun sensitiveTap(args: JsonObject): ApprovalRequest? {
        val labels = tapLabels(args)
        val (label, kind) = labels.firstNotNullOfOrNull { l -> SensitiveTaps.kind(l)?.let { l to it } } ?: return null
        val pkg = UiController.lastAppPackage().ifBlank { TapTargets.app }
        val app = pkg.takeIf { it.isNotBlank() }?.let { " in $it" }.orEmpty()
        return ApprovalRequest("Tap \"${label.take(80)}\"$app", reason = kind.what, alwaysAsk = true)
    }

    private fun typeText() = SimpleTool(
        name = "type_text",
        description = "Type into a text field: id from read_screen (a line marked edit), or the focused field " +
            "if id is omitted. Replaces the field's text unless append=true; clear with text=\"\". submit=true then " +
            "presses Enter/Search. The field is read back to confirm. A one-time code stand-in such as {code:1} " +
            "is typed as the real code.",
        risk = Risk.Act,
        parameters = schema {
            string("text", "Text to enter.", required = true)
            string("id", "Field id from the latest read_screen.")
            boolean("append", "Add to the existing text instead of replacing it. Default false.")
            boolean("submit", "Press the keyboard's Enter/Search/Send key afterwards. Default false.")
        },
        usesPhoneUi = true,
    ) { args, _ ->
        ownApp()?.let { return@SimpleTool it }
        val raw = args.string("text")
        if (args.optBoolean("append") != true) newItem(raw)?.let { return@SimpleTool ToolResult.error(it) }
        val text = OneTimeCodes.fill(raw)
        val passwordOk = mayTypePassword(raw)
        UiController.tool { svc ->
            val typed = UiController.typeText(
                svc,
                args.optString("id"),
                text,
                append = args.optBoolean("append") == true,
                submit = args.optBoolean("submit") == true,
                passwordOk = passwordOk,
            )
            UiController.outcome(svc, OneTimeCodes.hide(typed.summary), verified = typed.verified)
        }
    }

    /**
     * A tap or typing in ATOM's own app during a task is refused ([OwnScreen.refusal]): the text there is the user's
     * next message, queued for after this task. Allowed when the user's request is about ATOM, and outside a task.
     */
    private suspend fun ownApp(): ToolResult? {
        val words = kotlinx.coroutines.currentCoroutineContext()[atom.core.agent.RunTrust]?.userWords?.invoke() ?: return null
        val front = Accessibility.foregroundPackage() ?: UiController.lastAppPackage()
        return OwnScreen.refusal(front, context.packageName, words)?.let { ToolResult.error(it) }
    }

    /**
     * A password field takes only what the user wrote in this chat, a one-time code ATOM found (a stand-in), or
     * nothing (clearing it). Anything else, such as a password read from a note or a page, is handed to the user.
     */
    private suspend fun mayTypePassword(raw: String): Boolean {
        if (raw.isEmpty() || OneTimeCodes.hasToken(raw)) return true
        val own = kotlinx.coroutines.currentCoroutineContext()[atom.core.agent.RunTrust]?.userWords?.invoke() ?: return true
        return own.contains(raw)
    }

    private fun paste() = SimpleTool(
        name = "paste_text",
        description = "Paste into a text field (id from read_screen, or the focused field). With text, that text is " +
            "put on the clipboard first. Use when type_text is refused or for long text.",
        risk = Risk.Act,
        parameters = schema {
            string("id", "Field id from the latest read_screen.")
            string("text", "Text to place on the clipboard and paste. Omit to paste what is already there.")
        },
        usesPhoneUi = true,
    ) { args, _ ->
        ownApp()?.let { return@SimpleTool it }
        // Text the model gives is checked. Without text the clipboard is checked too: the model can fill it itself
        // (set_clipboard), so it may go into a password field only when the user wrote it; unreadable means no.
        val given = args.optString("text")
        val passwordOk = if (given != null) {
            mayTypePassword(given)
        } else {
            val clip = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
                runCatching {
                    context.getSystemService(android.content.ClipboardManager::class.java)
                        ?.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(context)?.toString()
                }.getOrNull()
            }
            clip != null && mayTypePassword(clip)
        }
        UiController.tool { svc ->
            args.optString("text")?.let { raw ->
                val t = OneTimeCodes.fill(raw)
                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
                    val clip = android.content.ClipData.newPlainText("Atom", t)
                    // A one-time code stays out of the clipboard preview and the keyboard's clipboard history.
                    if (t != raw && android.os.Build.VERSION.SDK_INT >= 33) {
                        clip.description.extras = android.os.PersistableBundle().apply { putBoolean(android.content.ClipDescription.EXTRA_IS_SENSITIVE, true) }
                    }
                    svc.getSystemService(android.content.ClipboardManager::class.java)?.setPrimaryClip(clip)
                }
            }
            val typed = UiController.paste(svc, args.optString("id"), passwordOk)
            UiController.outcome(svc, OneTimeCodes.hide(typed.summary), verified = typed.verified)
        }
    }

    private val directions = listOf("up", "down", "left", "right")

    private fun scroll() = SimpleTool(
        name = "scroll",
        description = "Scroll a list or page. direction names the content you want to see: down reveals what " +
            "is further down. Without id, scrolls the largest scrollable area on screen.",
        risk = Risk.Act,
        parameters = schema {
            string("direction", "Which way to scroll.", required = true, enum = directions)
            string("id", "Id of the list (or any element inside it) from read_screen.")
        },
        usesPhoneUi = true,
    ) { args, _ ->
        val direction = args.string("direction").lowercase()
        if (direction !in directions) throw ToolArgumentException("direction must be one of ${directions.joinToString()}")
        UiController.tool { svc ->
            UiController.scrollChecked(svc, args.optString("id"), direction)
        }
    }

    private fun swipe() = SimpleTool(
        name = "swipe",
        description = "Drag a finger between two screen points in pixels, over duration_ms (default 300). " +
            "For gestures scroll cannot express: pagers, sliders, pull-to-refresh, dismissing cards.",
        risk = Risk.Act,
        parameters = schema {
            integer("x1", "Start x.", required = true)
            integer("y1", "Start y.", required = true)
            integer("x2", "End x.", required = true)
            integer("y2", "End y.", required = true)
            integer("duration_ms", "Gesture length, 50-5000. Default 300; longer is slower and more precise.")
        },
        usesPhoneUi = true,
    ) { args, _ ->
        val ms = (args.optInt("duration_ms") ?: 300).toLong().coerceIn(50, 5_000)
        val sh = UiController.shell
        if (Accessibility.service == null && ShellUi.usable(sh)) {
            val ok = ShellUi.swipe(sh!!, args.int("x1"), args.int("y1"), args.int("x2"), args.int("y2"), ms)
            return@SimpleTool if (ok) ToolResult.ok("Outcome: submitted, unconfirmed. Swiped via shell input; call read_screen.")
            else ToolResult.error("The shell input command failed.")
        }
        UiController.tool { svc ->
            UiController.checked(svc, action = { UiController.swipe(svc, args.int("x1"), args.int("y1"), args.int("x2"), args.int("y2"), ms) })
        }
    }

    private val globals = listOf("back", "home", "recents", "notifications", "quick_settings", "lock_screen")

    private fun globalAction() = SimpleTool(
        name = "global_action",
        description = "System navigation: back, home, recents (app switcher), notifications (open the shade), " +
            "quick_settings, lock_screen. For power, volume and mute keys use press_key.",
        risk = Risk.Act,
        parameters = schema {
            string("action", "The system action.", required = true, enum = globals)
        },
        usesPhoneUi = true,
    ) { args, _ ->
        val action = args.string("action").lowercase()
        val sh = UiController.shell
        if (Accessibility.service == null && ShellUi.usable(sh)) {
            val key = when (action) {
                "back" -> "KEYCODE_BACK"; "home" -> "KEYCODE_HOME"; "recents" -> "KEYCODE_APP_SWITCH"
                "notifications" -> null; "quick_settings" -> null; else -> "KEYCODE_SLEEP"
            }
            val cmd = when (action) {
                "notifications" -> "cmd statusbar expand-notifications"
                "quick_settings" -> "cmd statusbar expand-settings"
                else -> "input keyevent $key"
            }
            return@SimpleTool if (sh!!.run(cmd, 10_000).ok) ToolResult.ok("Outcome: submitted, unconfirmed. Performed $action via shell; call read_screen.")
            else ToolResult.error("The shell could not perform $action.")
        }
        UiController.tool { svc -> UiController.checked(svc, action = { UiController.globalAction(svc, action) }, appsOnly = false) }
    }
}
