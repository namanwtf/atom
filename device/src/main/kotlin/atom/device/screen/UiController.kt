package atom.device.screen

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.ClipData
import android.content.ClipboardManager
import android.graphics.Path
import android.os.Bundle
import android.view.WindowManager
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction
import android.view.accessibility.AccessibilityWindowInfo
import atom.core.tool.ActionOutcome
import atom.core.tool.ToolResult
import atom.device.Accessibility
import atom.device.AccessibilityRestore
import atom.device.AtomAccessibilityService
import atom.device.ShellExecutor
import atom.device.ShellTier
import atom.ui.feature.PhonePace
import atom.ui.feature.TapPointer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlin.coroutines.resume

/**
 * All screen reads and actions. Tree work runs on one background thread (accessibility calls are
 * blocking binder IPC and must not touch the main thread); that thread also owns the id map, the only
 * place live [AccessibilityNodeInfo]s are kept, and only until the next read.
 */
internal object UiController {
    const val NOT_CONNECTED =
        "ATOM's accessibility service is not running, so the screen cannot be read or controlled. " +
            "Ask the user to enable ATOM in Settings > Accessibility, then try again."

    private const val MAX_NODES = 1_500
    /** The longest one look at an app's nodes may take (see [nodesOf]). */
    private const val NODES_BUDGET_MS = 2_500L
    /** The longest one read of the screen's tree may take (see [snapshot]). */
    private const val SNAPSHOT_BUDGET_MS = 8_000L
    private const val MAX_DEPTH = 64

    /** Room for the outline a lookup by name renders (only to find the element; nothing is shown). */
    private const val LOOKUP_CHARS = 30_000

    /** Half the size of the pointer's ring around a bare point, in dp. */
    private const val POINT_AIM_DP = 22f

    @OptIn(ExperimentalCoroutinesApi::class)
    private val ui = Dispatchers.IO.limitedParallelism(1)
    private val scope = CoroutineScope(SupervisorJob() + ui)

    /** [label] is what the element's line in read_screen said, for finding it by its text ([byText]). */
    private class Ref(val node: AccessibilityNodeInfo, val fingerprint: String, val label: String = "")

    /** id ("n12") to live node from the latest read. Touched only on [ui]. */
    private var registry: Map<String, Ref> = emptyMap()

    /**
     * id to the label its line showed in the latest read of this task, kept (as text only) when the live nodes are
     * dropped, so an id the model still holds can be found again by what it said. Touched only on [ui].
     */
    @Volatile
    private var lastLabels: Map<String, String> = emptyMap()

    /** The app the latest read showed, for approval prompts. */
    @Volatile
    private var lastApp: String = ""

    /** True when the latest read showed a password field: its picture is then never read ([lastShowsPassword]). */
    @Volatile
    private var lastPassword = false

    /**
     * What the element [id] showed in the latest read (or [id] itself when the model named the element by its text),
     * for deciding before a tap whether it pays, deletes or posts ([SensitiveTaps]). Safe from any thread.
     */
    fun labelOf(id: String): String? =
        lastLabels[keyOf(id)]?.takeIf { it.isNotBlank() } ?: id.takeIf { ElementNames.isName(it) }

    /** The package of the app the latest read showed, or "". */
    fun lastAppPackage(): String = lastApp

    /** The labels of the latest read's elements (for deciding whether to read the screen's picture too). */
    fun lastLabelTexts(): Collection<String> = lastLabels.values

    /** True when the latest read showed a password field, so the screen's picture must not be read. */
    fun lastShowsPassword(): Boolean = lastPassword

    /** A new task starts: ids from an earlier task's reads mean nothing to it. */
    fun newTask() {
        scope.launch { lastLabels = emptyMap() }
        lastPassword = false
        TapTargets.clear()
        WrongItem.reset()
        NewItem.reset()
    }

    /** Used for key-event fallbacks when the accessibility API cannot submit. */
    @Volatile
    var shell: ShellExecutor? = null

    fun reset() {
        scope.launch { replaceRegistry(emptyMap()) }
    }

    private fun replaceRegistry(next: Map<String, Ref>) {
        registry.values.forEach { it.node.release() }
        registry = next
    }

    /** Runs [block] against the connected service; [UiError]s become tool errors. */
    suspend fun <T> withService(block: suspend (AtomAccessibilityService) -> T): Result<T> {
        val svc = Accessibility.service ?: return Result.failure(UiError(NOT_CONNECTED))
        return try {
            Result.success(block(svc))
        } catch (e: UiError) {
            Result.failure(e)
        }
    }

    /** The screen tools (read_screen, tap, type, scroll, swipe, global actions): they wait for an unlocked screen. */
    suspend fun tool(block: suspend (AtomAccessibilityService) -> ToolResult): ToolResult {
        // Android sometimes switches phone control off (updates, crashes); switch it back on before giving up.
        val svc = Accessibility.service
            ?: AccessibilityRestore.restoreIfLost().let { Accessibility.service }
            ?: return ToolResult.error(NOT_CONNECTED)
        // Agent runs wait for an unlocked screen before the call, outside its timeout (PhoneScreen). Here, inside the
        // timeout, only a quick check: a screen that locked in between fails clearly instead of waiting.
        if (!ScreenGate.usable(svc)) return ToolResult.error(ScreenGate.LOCKED_NOW)
        return withService(block).getOrElse { ToolResult.error(it.message ?: "UI action failed") }
    }

    // ---- reading -------------------------------------------------------------------------------------

    suspend fun read(svc: AtomAccessibilityService, maxChars: Int): String = withContext(ui) {
        val windows = runCatching { svc.windows }.getOrDefault(emptyList())
        try {
            val root = svc.rootInActiveWindow
                ?: windows.firstOrNull { it.isActive || it.isFocused }?.root
                ?: windows.filter { it.type == AccessibilityWindowInfo.TYPE_APPLICATION }.maxByOrNull { it.layer }?.root
                ?: throw UiError(
                    "No window could be read (screen locked, transitioning, or protected). " +
                        "Wait a moment, then call read_screen again.",
                )
            val screen = screenBox(svc)
            val raw = ArrayList<AccessibilityNodeInfo>()
            val read = snapshot(root, raw, 0)
            // ATOM's own chat: what the user typed meanwhile is their next message, never orders for this task.
            val tree = if (root.packageName?.toString() == svc.packageName) OwnScreen.mask(read) else read
            val result = ScreenRenderer.render(listOf(tree), screen, maxChars)
            // Where each element is, as plain data, so a tap by coordinates is checked like a tap by id.
            val bounds = android.graphics.Rect()
            TapTargets.remember(
                result.ids.mapValues { (_, h) -> raw[h].getBoundsInScreen(bounds).let { Box(bounds.left, bounds.top, bounds.right, bounds.bottom) } },
                result.labels,
                root.packageName?.toString(),
            )

            val keep = result.ids.mapValues { (id, handle) -> raw[handle].let { Ref(it, it.fingerprint(), result.labels[id].orEmpty()) } }
            val kept = java.util.Collections.newSetFromMap(java.util.IdentityHashMap<AccessibilityNodeInfo, Boolean>())
            keep.values.forEach { kept += it.node }
            raw.forEach { if (it !in kept) it.release() }
            replaceRegistry(keep)
            lastLabels = result.labels
            lastApp = root.packageName?.toString().orEmpty()
            lastPassword = ScreenRenderer.showsPassword(tree)
            ShellUi.forget()

            buildString {
                append("app: ").append(root.packageName ?: "unknown")
                append("  screen: ").append(screen.width).append('x').append(screen.height)
                if (windows.any { it.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD }) append("  keyboard: open")
                val others = windows.filter { it.type == AccessibilityWindowInfo.TYPE_APPLICATION && !it.isActive }
                    .mapNotNull { it.title?.toString()?.takeIf(String::isNotBlank) }
                if (others.isNotEmpty()) append("\nother windows: ").append(others.joinToString(", "))
                append('\n').append(result.text)
                Interruptions.hint(root.packageName?.toString(), result.labels)?.let { append('\n').append(it) }
            }
        } finally {
            windows.forEach { it.release() }
        }
    }

    /** What [glance] read: the app in front, its outline, and whether a password field is on screen. */
    class GlanceText(val packageName: String?, val text: String, val passwordShown: Boolean)

    /**
     * One read of the app in front for "Hey ATOM", with read_screen's own walk and outline. Unlike [read] it keeps
     * no node: the agent's element ids from its latest read_screen stay valid.
     */
    suspend fun glance(svc: AtomAccessibilityService, maxChars: Int): GlanceText? = withContext(ui) {
        val root = svc.rootInActiveWindow ?: return@withContext null
        val raw = ArrayList<AccessibilityNodeInfo>()
        try {
            val tree = snapshot(root, raw, 0)
            // A look, not a read: no element ids, so nothing in it can be mistaken for a tap target.
            val result = ScreenRenderer.render(listOf(tree), screenBox(svc), maxChars, withIds = false)
            GlanceText(root.packageName?.toString(), result.text, ScreenRenderer.showsPassword(tree))
        } finally {
            if (raw.isEmpty()) root.release()
            raw.forEach { runCatching { it.release() } }
        }
    }

    /**
     * The tree under [n], up to [MAX_NODES] nodes. An app whose main thread is busy answers each node slowly: past
     * [until] (uptime ms, [SNAPSHOT_BUDGET_MS] from the first call) the nodes not yet read are left out, so a read
     * returns what it has instead of outlasting the step.
     */
    private fun snapshot(
        n: AccessibilityNodeInfo,
        raw: MutableList<AccessibilityNodeInfo>,
        depth: Int,
        until: Long = android.os.SystemClock.uptimeMillis() + SNAPSHOT_BUDGET_MS,
    ): UiNode {
        val handle = raw.size
        raw += n
        val visible = n.isVisibleToUser
        val children = if (visible && depth < MAX_DEPTH) {
            (0 until n.childCount).mapNotNull { i ->
                if (raw.size >= MAX_NODES || android.os.SystemClock.uptimeMillis() >= until) null
                else n.getChild(i)?.let { snapshot(it, raw, depth + 1, until) }
            }
        } else {
            emptyList()
        }
        @Suppress("DEPRECATION")
        return UiNode(
            handle = handle,
            bounds = n.box(),
            className = n.className?.toString(),
            text = n.text?.toString(),
            desc = n.contentDescription?.toString(),
            hint = n.hintText?.toString(),
            viewId = n.viewIdResourceName,
            visible = visible,
            clickable = n.isClickable,
            longClickable = n.isLongClickable,
            editable = n.isEditable,
            scrollable = n.isScrollable,
            checkable = n.isCheckable,
            checked = n.isChecked,
            selected = n.isSelected,
            focused = n.isFocused,
            enabled = n.isEnabled,
            password = n.isPassword,
            showingHint = n.isShowingHintText,
            children = children,
        )
    }

    fun screenBox(svc: AccessibilityService): Box = try {
        val b = svc.getSystemService(WindowManager::class.java).maximumWindowMetrics.bounds
        Box(b.left, b.top, b.right, b.bottom)
    } catch (e: Exception) {
        val m = svc.resources.displayMetrics
        Box(0, 0, m.widthPixels, m.heightPixels)
    }

    /** Packages of the app windows on screen now (the active one first: split screen, pop-ups); empty if unreadable. */
    suspend fun visiblePackages(svc: AccessibilityService): List<String> = withContext(ui) {
        val out = LinkedHashSet<String>()
        svc.rootInActiveWindow?.let { r ->
            try { r.packageName?.toString()?.let(out::add) } finally { r.release() }
        }
        for (w in runCatching { svc.windows }.getOrDefault(emptyList())) {
            if (w.type != AccessibilityWindowInfo.TYPE_APPLICATION) continue
            val r = runCatching { w.root }.getOrNull() ?: continue
            try { r.packageName?.toString()?.let(out::add) } finally { r.release() }
        }
        out.toList()
    }

    /**
     * On the home screen app or the system UI (where recent apps are shown): the first of [labels] that names a large
     * part of the screen (a recent-apps card shows that app's last screen), or [RECENTS] when the screen is recent
     * apps whose cards are not named; on the home screen app, anything but its icons, dock or app drawer counts as
     * recent apps. Small nodes (an icon and its name on the home screen) do not name a card. Null when nothing
     * matches or the screen is another app's.
     */
    suspend fun recentCardOf(svc: AccessibilityService, labels: List<String>): String? = withContext(ui) {
        if (labels.isEmpty()) return@withContext null
        val root = svc.rootInActiveWindow ?: return@withContext null
        val pkg = root.packageName?.toString()
        if (pkg != "com.android.systemui" && pkg != homePackage(svc)) {
            root.release()
            return@withContext null
        }
        val metrics = svc.resources.displayMetrics
        val minArea = metrics.widthPixels.toLong() * metrics.heightPixels / 10
        val wanted = labels.map { it to it.trim().lowercase() }.filter { it.second.length >= 2 }
        val queue = ArrayDeque<AccessibilityNodeInfo>().apply { add(root) }
        val bounds = android.graphics.Rect()
        var seen = 0
        var hit: String? = null
        var recents = false
        var homeSeen = false
        while (queue.isNotEmpty()) {
            val n = queue.removeFirst()
            if (hit == null && seen < RECENT_NODES) {
                seen++
                if (n.isVisibleToUser) {
                    val id = n.viewIdResourceName?.substringAfter(":id/")
                    if (id != null) {
                        if (!recents) recents = RECENTS_IDS.containsMatchIn(id)
                        if (!homeSeen) homeSeen = HOME_IDS.containsMatchIn(id)
                    }
                }
                n.getBoundsInScreen(bounds)
                if (bounds.width().toLong() * bounds.height() >= minArea) {
                    val name = listOfNotNull(n.contentDescription, n.text).joinToString(" ").lowercase()
                    if (name.isNotBlank()) hit = wanted.firstOrNull { name.contains(it.second) }?.first
                }
                for (i in 0 until n.childCount) n.getChild(i)?.let(queue::add)
            }
            n.release()
        }
        // The home screen app shows recent apps too, often with nothing readable on them: unless its icons, dock or
        // app drawer are on screen, it counts as recent apps.
        hit ?: RECENTS.takeIf { recents || (pkg != "com.android.systemui" && !homeSeen) }
    }

    /** View ids of the home screen itself: the pages of icons, the dock, the app drawer and its search. */
    private val HOME_IDS = Regex("(?i)^(workspace.*|hotseat.*|apps_view|all_apps.*|apps_list_view|search_container.*|page_indicator.*)$")

    /** [recentCardOf]'s answer for recent apps whose cards it cannot name. */
    const val RECENTS = ""

    /** View ids recent-apps screens use for the card list and each card's picture (Android's own and common skins). */
    private val RECENTS_IDS = Regex("(?i)^(overview_panel|recents.*|.*snapshot.*|task_?view.*|.*task_?thumbnail.*|thumbnail_view)$")

    @Volatile
    private var home: Pair<Long, String?>? = null

    private fun homePackage(svc: AccessibilityService): String? {
        val now = android.os.SystemClock.elapsedRealtime()
        home?.let { (at, pkg) -> if (now - at < 60_000) return pkg }
        val pkg = runCatching {
            svc.packageManager.resolveActivity(
                android.content.Intent(android.content.Intent.ACTION_MAIN).addCategory(android.content.Intent.CATEGORY_HOME),
                android.content.pm.PackageManager.MATCH_DEFAULT_ONLY,
            )?.activityInfo?.packageName
        }.getOrNull()
        home = now to pkg
        return pkg
    }

    private const val RECENT_NODES = 600

    suspend fun foreground(svc: AccessibilityService): String = withContext(ui) {
        val root = svc.rootInActiveWindow ?: return@withContext "unknown"
        try {
            root.packageName?.toString() ?: "unknown"
        } finally {
            root.release()
        }
    }

    // ---- node lookup ---------------------------------------------------------------------------------

    /** The cached node for [id], refreshed; throws a stale-id error the model can act on. */
    private fun resolve(svc: AccessibilityService, id: String): AccessibilityNodeInfo {
        val key = keyOf(id)
        registry[key]?.let { ref ->
            val n = ref.node
            if (!n.refresh() || !n.isVisibleToUser || n.fingerprint() != ref.fingerprint) {
                throw UiError("Element $key is stale (the screen changed since the last read). Call read_screen again for fresh ids.")
            }
            return n
        }
        // An id of this task's latest read whose node was dropped: the element that showed the same text, if it is on
        // the screen now.
        lastLabels[key]?.takeIf { ElementNames.isName(it) }?.let { label -> found(svc, label)?.let { return it } }
        // A small model often names the element instead of giving its id ("network-internet"): the element with that
        // text is used then, from the latest read if it is still there, else from the screen as it is now.
        if (ElementNames.isName(id)) {
            byText(id)?.let { ref ->
                val n = ref.node
                if (n.refresh() && n.isVisibleToUser && n.fingerprint() == ref.fingerprint) return n
            }
            found(svc, id)?.let { return it }
        }
        throw UiError("Unknown element id '$id'. Ids come from the latest read_screen only; call read_screen again.")
    }

    /**
     * The text fields of the latest read that are still on screen, by id, for the error when the model types into
     * something else: a small model told only "not a text field" tried the same wrong id again and again (a phone test
     * in a notes app typed into a "Text note" choice five times while the name field sat focused). Call on [ui].
     */
    private fun textFieldsHint(): String {
        val fields = registry.entries
            .filter { (_, ref) -> ref.node.refresh() && ref.node.isVisibleToUser && ref.node.isEditable && ref.node.fingerprint() == ref.fingerprint }
            .sortedBy { (key, _) -> key.removePrefix("n").toIntOrNull() ?: Int.MAX_VALUE }
            .take(4)
            .map { (key, ref) ->
                val name = ref.label.takeIf { it.isNotBlank() }?.let { " \"${it.take(40)}\"" }.orEmpty()
                key + name + if (ref.node.isFocused) " (focused)" else ""
            }
        return if (fields.isEmpty()) {
            " There is no text field among the ids of the latest read_screen; tap the place to type first, then read_screen again."
        } else {
            " Type into a field marked 'edit': " + fields.joinToString(", ") + "."
        }
    }

    /** The node [lookup] found, kept until the next lookup; touched only on [ui]. */
    private var looseNode: AccessibilityNodeInfo? = null

    /** The name [looseNode] was found for, while one tap runs (its check, its try and its retry); else null. */
    private var looseName: String? = null

    /** The element named [name]: the one this tap already found while it is still on screen, else a fresh [lookup]. */
    private fun found(svc: AccessibilityService, name: String): AccessibilityNodeInfo? {
        looseNode?.takeIf { looseName == name && it.refresh() && it.isVisibleToUser }?.let { return it }
        return lookup(svc, name).also { looseName = if (it != null) name else null }
    }

    /** Where an action is aimed: the window (null: the app in front) and, for an element, its box on screen. */
    internal class Aim(val window: Int?, val box: Box?)

    /** The element [id] (see [resolve]): its window, and its box when [withBox]. */
    private suspend fun aimAt(svc: AccessibilityService, id: String, withBox: Boolean): Aim = withContext(ui) {
        val n = resolve(svc, id)
        Aim(n.windowId.takeIf { it >= 0 }, if (withBox) n.box() else null)
    }

    /**
     * The element named [name] on the screen as it is now: one walk like read_screen's, without touching the ids of
     * the model's latest read (they stay what the model saw).
     */
    private fun lookup(svc: AccessibilityService, name: String): AccessibilityNodeInfo? {
        val root = svc.rootInActiveWindow ?: return null
        val raw = ArrayList<AccessibilityNodeInfo>()
        val result = ScreenRenderer.render(listOf(snapshot(root, raw, 0)), screenBox(svc), LOOKUP_CHARS)
        val ids = result.ids.keys.toList()
        val labels = ids.map { ElementNames.Label(result.labels[it], raw[result.ids.getValue(it)].isClickable) }
        val pick = ElementNames.match(name, labels)?.let { raw[result.ids.getValue(ids[it])] }
        raw.forEach { if (it !== pick) it.release() }
        looseNode?.release()
        looseNode = pick
        return pick
    }

    private fun keyOf(id: String): String = id.trim().lowercase().removePrefix("#").let { if (it.startsWith("n")) it else "n$it" }

    /** True when [id] is not an id of the latest read but was matched to an element by its text. */
    private fun byTextOnly(id: String): Boolean = registry[keyOf(id)] == null

    /** The element of the latest read whose text or description is what [name] says ([ElementNames.match]). */
    private fun byText(name: String): Ref? {
        val labels = registry.values.map { ref -> ElementNames.Label(ref.label, ref.node.isClickable) }
        val i = ElementNames.match(name, labels) ?: return null
        return registry.values.elementAt(i)
    }

    /** [n] itself or its nearest ancestor matching [test]; ancestors obtained go into [bag]. */
    private fun selfOrAncestor(n: AccessibilityNodeInfo, bag: NodeBag, test: (AccessibilityNodeInfo) -> Boolean): AccessibilityNodeInfo? {
        var cur = n
        repeat(10) {
            if (test(cur)) return cur
            cur = bag.add(cur.parent) ?: return null
        }
        return null
    }

    private fun findDescendant(n: AccessibilityNodeInfo, bag: NodeBag, test: (AccessibilityNodeInfo) -> Boolean): AccessibilityNodeInfo? {
        val queue = ArrayDeque<AccessibilityNodeInfo>().apply { add(n) }
        var visited = 0
        while (queue.isNotEmpty() && visited++ < 300) {
            val cur = queue.removeFirst()
            if (cur !== n && test(cur)) return cur
            for (i in 0 until cur.childCount) bag.add(cur.getChild(i))?.let(queue::add)
        }
        return null
    }

    // ---- actions -------------------------------------------------------------------------------------

    /**
     * Taps [id] (or the point [x],[y]) and checks that the screen reacted. When nothing at all happened, it tries the
     * one other way once (see [ActionCheck.retryWay]) before reporting "submitted, unconfirmed".
     */
    suspend fun tap(svc: AtomAccessibilityService, id: String?, x: Int?, y: Int?, long: Boolean, suffix: String = ""): ToolResult {
        val point = if (id == null) requirePoint(svc, x, y) else null
        aim(svc, id, point)
        var first = ActionCheck.TapWay.Click
        withContext(ui) { looseName = null }
        // A tap that cannot change anything (a field that has the cursor already, an option already chosen) says so,
        // so the model goes on instead of tapping it again.
        val already = if (id != null && !long) withContext(ui) { runCatching { alreadyNote(resolve(svc, id)) }.getOrNull() } else null
        return checked(
            svc,
            nothingNote = already ?: " Nothing visibly changed; call read_screen to check before acting again.",
            // The element is found first, so the screen is read before the tap from the window it is in.
            target = id?.let { { aimAt(svc, it, withBox = true) } },
            action = {
                val (done, way) = tapOnce(svc, id, point, long, null)
                first = way
                done + suffix
            },
            retry = {
                // A bare point: the element of the latest read under it, by its click action; else the same touch.
                val under = point?.let { (px, py) -> ActionCheck.elementAt(px, py, candidates(long)) }
                if (under != null) {
                    tapOnce(svc, under.id, null, long, ActionCheck.TapWay.Click).first.let { "by tapping the element under it ($it)" }
                } else {
                    val way = ActionCheck.retryWay(first, element = id != null)
                    tapOnce(svc, id, point, long, way).first.let { "as a ${if (way == ActionCheck.TapWay.Click) "click action" else "touch"} ($it)" }
                }
            },
        )
    }

    /** What to say when a tap on [n] changes nothing because there was nothing to change; null otherwise. */
    private fun alreadyNote(n: AccessibilityNodeInfo): String? = when {
        n.isEditable && n.isFocused ->
            " Nothing changed: this text field already has the cursor. Type into it with type_text and this same id, " +
                "instead of tapping it again."
        n.isCheckable && n.isChecked ->
            " Nothing changed: this option is already chosen. Go on with the next step (for example OK or Save) " +
                "instead of tapping it again."
        else -> null
    }

    /** Where an element is for show-me mode's ring: its box on screen, its text, its app and its window's title. */
    internal class Spot(val box: Box, val label: String?, val pkg: String?, val title: String?, val screen: Box)

    /** The element [id] of the latest read (or named by its text), for show-me mode's ring; throws a [UiError] the model can act on. */
    suspend fun spotOf(svc: AccessibilityService, id: String): Spot = withContext(ui) {
        val n = resolve(svc, id)
        @Suppress("DEPRECATION")
        val label = (n.text?.takeUnless { n.isShowingHintText } ?: n.contentDescription)?.toString()?.replace(Regex("\\s+"), " ")?.trim()
            ?.takeIf { it.isNotEmpty() } ?: lastLabels[keyOf(id)]?.takeIf { it.isNotBlank() }
            // A row found by its text reports no text itself: the words inside it, or the name it was found by.
            ?: textBelow(n) ?: id.trim().takeIf { ElementNames.isName(it) }
        val screen = screenBox(svc)
        val title = runCatching { svc.windows.firstOrNull { it.id == n.windowId }?.title?.toString() }.getOrNull()
        Spot(n.box().clampTo(screen), label?.take(60), n.packageName?.toString(), title, screen)
    }

    /** The first text or description inside [n] (a row's title), a few levels down; call on [ui]. */
    private fun textBelow(n: AccessibilityNodeInfo, depth: Int = 0): String? {
        if (depth > 3) return null
        for (i in 0 until n.childCount) {
            val c = n.getChild(i) ?: continue
            try {
                @Suppress("DEPRECATION")
                val own = (c.text?.takeUnless { c.isShowingHintText } ?: c.contentDescription)?.toString()?.replace(Regex("\\s+"), " ")?.trim()
                val t = own?.takeIf { it.isNotEmpty() } ?: textBelow(c, depth + 1)
                if (t != null) return t
            } finally {
                c.release()
            }
        }
        return null
    }

    /** The app in front and its window's title, for a show-me step with nothing to ring. */
    suspend fun frontOf(svc: AccessibilityService): Pair<String?, String?> = withContext(ui) {
        val root = svc.rootInActiveWindow ?: return@withContext null to null
        try {
            val title = runCatching { svc.windows.firstOrNull { it.id == root.windowId }?.title?.toString() }.getOrNull()
            root.packageName?.toString() to title
        } finally {
            root.release()
        }
    }

    /**
     * Shows the run overlay's pointer on what is about to be tapped and waits until it got there ([TapPointer]); a
     * no-op while the overlay is not listening (no run on screen, overlays not allowed).
     */
    private suspend fun aim(svc: AtomAccessibilityService, id: String?, point: Pair<Int, Int>?) {
        if (!TapPointer.listening) return
        val target = if (id != null) {
            withContext(ui) {
                runCatching {
                    val n = resolve(svc, id)
                    @Suppress("DEPRECATION")
                    val label = (n.text?.takeUnless { n.isShowingHintText } ?: n.contentDescription)?.toString()?.replace(Regex("\\s+"), " ")
                    n.box().clampTo(screenBox(svc)) to label?.take(40)
                }.getOrNull()
            }
        } else {
            point?.let { (px, py) ->
                val r = (POINT_AIM_DP * svc.resources.displayMetrics.density).toInt()
                Box(px - r, py - r, px + r, py + r) to null
            }
        } ?: return
        val (b, label) = target
        TapPointer.aimAt(b.left, b.top, b.right, b.bottom, label)
    }

    /**
     * One tap, the given [way] or (null) the usual one: an element's click action, else a touch at its centre; a point
     * is always a touch. Returns what was done and how.
     */
    private suspend fun tapOnce(
        svc: AtomAccessibilityService,
        id: String?,
        point: Pair<Int, Int>?,
        long: Boolean,
        way: ActionCheck.TapWay?,
    ): Pair<String, ActionCheck.TapWay> {
        val verb = if (long) "Long-pressed" else "Tapped"
        if (id == null) {
            val (px, py) = point ?: throw UiError("Give either an element id from read_screen, or both x and y.")
            val dropped = ActionFaults.miss()
            if (!dropped && !tapAt(svc, px, py, long)) throw UiError("The system rejected the gesture at ($px,$py).")
            return "$verb ($px,$py)" to ActionCheck.TapWay.Gesture
        }
        val target = withContext(ui) {
            withBag { bag ->
                val n = resolve(svc, id)
                val label = n.shortLabel() + if (byTextOnly(id)) " (found by its text)" else ""
                // Counted only for a tap that is really about to go out, never for one that failed before it.
                val dropped = ActionFaults.miss()
                val action = if (long) AccessibilityNodeInfo.ACTION_LONG_CLICK else AccessibilityNodeInfo.ACTION_CLICK
                val actor = if (way == ActionCheck.TapWay.Gesture) null else selfOrAncestor(n, bag) { if (long) it.isLongClickable else it.isClickable }
                if (actor != null && actor.isEnabled && (dropped || actor.performAction(action))) {
                    TapPlan(done = "$verb $id$label", way = ActionCheck.TapWay.Click)
                } else {
                    val c = n.box().clampTo(screenBox(svc))
                    TapPlan(
                        fallback = c.centerX to c.centerY,
                        done = "$verb $id$label by touch at (${c.centerX},${c.centerY})",
                        way = ActionCheck.TapWay.Gesture,
                        dropped = dropped,
                    )
                }
            }
        }
        target.fallback?.let { (px, py) ->
            if (!target.dropped && !tapAt(svc, px, py, long)) throw UiError("Could not tap $id: neither the click action nor a gesture worked.")
        }
        return target.done to target.way
    }

    private class TapPlan(val done: String, val way: ActionCheck.TapWay, val fallback: Pair<Int, Int>? = null, val dropped: Boolean = false)

    /** The elements of the latest read_screen that are still on screen unchanged, for tapping by area or by point. */
    private suspend fun candidates(long: Boolean): List<TapArea.Candidate> = withContext(ui) {
        registry.mapNotNull { (id, ref) ->
            val n = ref.node
            if (!n.refresh() || !n.isVisibleToUser || n.fingerprint() != ref.fingerprint) {
                null
            } else {
                TapArea.Candidate(id, n.box(), clickable = if (long) n.isLongClickable else n.isClickable)
            }
        }
    }

    /**
     * Tap by area: the best element of the latest read_screen inside [region] (see [TapArea.best]); without one,
     * the centre of the region.
     */
    suspend fun tapArea(svc: AtomAccessibilityService, region: Box, long: Boolean): ToolResult {
        val screen = screenBox(svc)
        TapArea.best(region, candidates(long))?.let { return tap(svc, it.id, null, null, long, " (best element in the area)") }
        val (x, y) = TapArea.centre(region, screen)
            ?: throw UiError("The area is outside the screen (${screen.width}x${screen.height}).")
        return tap(svc, null, x, y, long, " (the centre of the area)")
    }

    private fun requirePoint(svc: AccessibilityService, x: Int?, y: Int?): Pair<Int, Int> {
        if (x == null || y == null) throw UiError("Give either an element id from read_screen, or both x and y.")
        val s = screenBox(svc)
        if (x < s.left || x >= s.right || y < s.top || y >= s.bottom) {
            throw UiError("($x,$y) is outside the screen (${s.width}x${s.height}).")
        }
        return x to y
    }

    private suspend fun tapAt(svc: AccessibilityService, x: Int, y: Int, long: Boolean): Boolean {
        val path = Path().apply { moveTo(x.toFloat(), y.toFloat()) }
        return gesture(svc, path, if (long) 700 else 60)
    }

    suspend fun swipe(svc: AccessibilityService, x1: Int, y1: Int, x2: Int, y2: Int, durationMs: Long): String {
        requirePoint(svc, x1, y1)
        requirePoint(svc, x2, y2)
        val path = Path().apply {
            moveTo(x1.toFloat(), y1.toFloat())
            lineTo(x2.toFloat(), y2.toFloat())
        }
        if (!gesture(svc, path, durationMs.coerceIn(50, 5_000))) throw UiError("The system rejected the swipe gesture.")
        return "Swiped ($x1,$y1)→($x2,$y2) in ${durationMs}ms"
    }

    private suspend fun gesture(svc: AccessibilityService, path: Path, durationMs: Long): Boolean =
        suspendCancellableCoroutine { cont ->
            val g = GestureDescription.Builder()
                .addStroke(GestureDescription.StrokeDescription(path, 0, durationMs))
                .build()
            val accepted = svc.dispatchGesture(
                g,
                object : AccessibilityService.GestureResultCallback() {
                    override fun onCompleted(d: GestureDescription?) {
                        if (cont.isActive) cont.resume(true)
                    }

                    override fun onCancelled(d: GestureDescription?) {
                        if (cont.isActive) cont.resume(false)
                    }
                },
                null,
            )
            if (!accepted && cont.isActive) cont.resume(false)
        }

    class Typed(val summary: String, val verified: Boolean)

    /** Told to the model when it would type or paste into a password field what the user did not give it. */
    const val PASSWORD_HANDOVER = "This is a password field. ATOM only types a password the user wrote in this chat. " +
        "Stop here and ask the user to type the password themselves (they tap the field), then carry on when they say so."

    /**
     * [passwordOk]: the text may go into a password field (the user wrote it in this chat, or it clears the field).
     * Otherwise a password field is handed to the user ([PASSWORD_HANDOVER]).
     */
    suspend fun typeText(svc: AtomAccessibilityService, id: String?, text: String, append: Boolean, submit: Boolean, passwordOk: Boolean = true): Typed {
        var readBack = true
        val (summary, needsKeyEnter) = withContext(ui) {
            withBag { bag ->
                val start = if (id != null) {
                    resolve(svc, id)
                } else {
                    bag.add(svc.findFocus(AccessibilityNodeInfo.FOCUS_INPUT))
                        ?: throw UiError("No text field is focused. Pass the id of a field marked 'edit' from read_screen.")
                }
                val field = if (start.isEditable) start else findDescendant(start, bag) { it.isEditable }
                    ?: throw UiError("${id ?: "The focused element"} is not a text field." + textFieldsHint())
                if (field.isPassword && !passwordOk) throw UiError(PASSWORD_HANDOVER)
                if (!field.isFocused) field.performAction(AccessibilityNodeInfo.ACTION_FOCUS)

                val current = if (field.isShowingHintText) "" else field.text?.toString().orEmpty()
                val value = if (append) current + text else text
                val args = Bundle().apply {
                    putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, value)
                }
                var how = ""
                if (!field.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)) {
                    // Some custom fields ignore SET_TEXT but accept a paste over a full selection.
                    if (!pasteInto(svc, field, value, current.length)) {
                        throw UiError("The field refused the text (it accepts neither set-text nor paste). Try tapping it first, then type_text again.")
                    }
                    how = " via paste"
                }

                field.refresh()
                var shown = if (field.isShowingHintText) "" else field.text?.toString().orEmpty()
                if (!field.isPassword && shown != value && how.isEmpty()) {
                    // The field took the action but shows something else: one more way, a paste over its text.
                    if (pasteInto(svc, field, value, shown.length)) {
                        field.refresh()
                        shown = if (field.isShowingHintText) "" else field.text?.toString().orEmpty()
                        how = if (shown == value) " (set-text did not take, so it was pasted)" else " (tried set-text and paste)"
                    }
                }
                val check = when {
                    field.isPassword -> ""
                    shown == value -> ""
                    else -> {
                        readBack = false
                        " (field now shows \"${shown.take(60)}\")"
                    }
                }
                var enter = false
                var submitted = ""
                if (submit) {
                    if (field.performAction(AccessibilityAction.ACTION_IME_ENTER.id)) {
                        submitted = " and pressed Enter"
                    } else {
                        enter = true
                    }
                }
                val replaced = if (field.isPassword) "" else Typing.replacedNote(current, text, append)
                "Typed ${text.length} chars into ${id ?: "the focused field"}$how$check$replaced$submitted" to enter
            }
        }
        if (!needsKeyEnter) return Typed(summary, readBack)
        val sh = shell
        if (sh != null && sh.tier != ShellTier.App && sh.run("input keyevent 66", 5_000).exitCode == 0) {
            return Typed("$summary and pressed Enter", readBack)
        }
        return Typed("$summary, but Enter is not supported in this field; tap the app's send/search button instead", readBack)
    }

    /** Pastes the clipboard into [id] or the focused field and reads the field back. */
    suspend fun paste(svc: AtomAccessibilityService, id: String?, passwordOk: Boolean = true): Typed = withContext(ui) {
        withBag { bag ->
            val start = if (id != null) {
                resolve(svc, id)
            } else {
                bag.add(svc.findFocus(AccessibilityNodeInfo.FOCUS_INPUT))
                    ?: throw UiError("No text field is focused. Pass the id of a field marked 'edit' from read_screen.")
            }
            val field = if (start.isEditable) start else findDescendant(start, bag) { it.isEditable }
                ?: throw UiError("${id ?: "The focused element"} is not a text field." + textFieldsHint())
            if (field.isPassword && !passwordOk) throw UiError(PASSWORD_HANDOVER)
            if (!field.isFocused) field.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
            val before = if (field.isShowingHintText) "" else field.text?.toString().orEmpty()
            if (!field.performAction(AccessibilityNodeInfo.ACTION_PASTE)) {
                throw UiError("The field refused to paste. Long-press it and tap Paste instead.")
            }
            field.refresh()
            val after = if (field.isShowingHintText) "" else field.text?.toString().orEmpty()
            val changed = field.isPassword || after != before
            Typed("Pasted into ${id ?: "the focused field"}" + if (changed) "" else " (the field text did not change)", changed)
        }
    }

    /** Whether any visible node's text or description contains [needle] (case-insensitive). */
    suspend fun screenContains(svc: AtomAccessibilityService, needle: String): Boolean = withContext(ui) {
        withBag { bag ->
            val root = bag.add(svc.rootInActiveWindow) ?: return@withBag false
            val q = needle.lowercase()
            val queue = ArrayDeque<AccessibilityNodeInfo>().apply { add(root) }
            var visited = 0
            while (queue.isNotEmpty() && visited++ < MAX_NODES) {
                val n = queue.removeFirst()
                if (n.isVisibleToUser && !n.isPassword) {
                    val t = n.text?.toString()?.lowercase()
                    val d = n.contentDescription?.toString()?.lowercase()
                    if ((t != null && t.contains(q)) || (d != null && d.contains(q))) return@withBag true
                }
                for (i in 0 until n.childCount) bag.add(n.getChild(i))?.let(queue::add)
            }
            false
        }
    }

    /** The visible nodes of the active window, as plain data (see [VisibleNode]); nothing is kept. */
    suspend fun visibleNodes(svc: AccessibilityService): List<VisibleNode> = withContext(ui) {
        withBag { bag -> visibleWalk(svc, bag).first }
    }

    /**
     * Clicks the node [pick] chooses among [visibleNodes] (or its nearest clickable ancestor), in the same walk so the
     * choice and the click see one screen. When the click action is refused, a touch at the node's centre. Returns the
     * node and how it was pressed, or null when [pick] chose none.
     */
    suspend fun clickPicked(svc: AccessibilityService, pick: (List<VisibleNode>) -> Int?, touch: Boolean = false): Pair<VisibleNode, String>? {
        val (node, clicked) = withContext(ui) {
            withBag { bag ->
                val (seen, raw) = visibleWalk(svc, bag)
                val i = pick(seen) ?: return@withBag null
                if (touch) return@withBag seen[i] to false
                val target = selfOrAncestor(raw[i], bag) { it.isClickable && it.isEnabled }
                seen[i] to (target?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true)
            }
        } ?: return null
        if (clicked) return node to "click"
        val b = node.box
        return if (tapAt(svc, b.centerX, b.centerY, long = false)) node to "touch" else null
    }

    /**
     * Sets the text of the field [pick] chooses among [visibleNodes] to [value] (focusing it first), and reads it back.
     * False when no field was chosen or it did not take the text.
     */
    suspend fun setTextPicked(svc: AccessibilityService, pick: (List<VisibleNode>) -> Int?, value: String): Boolean = withContext(ui) {
        withBag { bag ->
            val (seen, raw) = visibleWalk(svc, bag)
            val field = pick(seen)?.let { raw[it] }?.takeIf { it.isEditable } ?: return@withBag false
            if (!field.isFocused) field.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
            val args = Bundle().apply { putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, value) }
            if (!field.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)) return@withBag false
            field.refresh()
            !field.isShowingHintText && field.text?.toString() == value
        }
    }

    /** One walk of the active window: the visible nodes as data and, at the same index, the live nodes (in [bag]). */
    private fun visibleWalk(svc: AccessibilityService, bag: NodeBag): Pair<List<VisibleNode>, List<AccessibilityNodeInfo>> {
        val root = bag.add(svc.rootInActiveWindow) ?: return emptyList<VisibleNode>() to emptyList()
        val seen = ArrayList<VisibleNode>()
        val raw = ArrayList<AccessibilityNodeInfo>()
        val queue = ArrayDeque<Pair<AccessibilityNodeInfo, Boolean>>().apply { add(root to false) }
        var visited = 0
        while (queue.isNotEmpty() && visited++ < MAX_NODES) {
            val (n, clickableAbove) = queue.removeFirst()
            val clickable = clickableAbove || n.isClickable
            if (n.isVisibleToUser) {
                val text = n.text?.toString()?.takeUnless { n.isShowingHintText || n.isPassword }
                seen += VisibleNode(n.viewIdResourceName, text, n.contentDescription?.toString(), clickable, n.isEditable, n.isEnabled, n.box())
                raw += n
            }
            for (i in 0 until n.childCount) bag.add(n.getChild(i))?.let { queue.add(it to clickable) }
        }
        return seen to raw
    }

    private suspend fun pasteInto(svc: AccessibilityService, field: AccessibilityNodeInfo, value: String, currentLength: Int): Boolean {
        withContext(Dispatchers.Main) {
            svc.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText("Atom", value))
        }
        if (currentLength > 0) {
            field.performAction(
                AccessibilityNodeInfo.ACTION_SET_SELECTION,
                Bundle().apply {
                    putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, 0)
                    putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, currentLength)
                },
            )
        }
        return field.performAction(AccessibilityNodeInfo.ACTION_PASTE)
    }

    /** Scrolls and checks that the content moved; a scroll action that moved nothing is tried once as a swipe. */
    suspend fun scrollChecked(svc: AtomAccessibilityService, id: String?, direction: String): ToolResult {
        var swiped = false
        withContext(ui) { looseName = null }
        return checked(
            svc,
            // A scrolled list shows other rows in the same places: any text that changed counts, so no box.
            target = id?.let { { aimAt(svc, it, withBox = false) } },
            action = { scroll(svc, id, direction, swipe = false).also { swiped = it.endsWith("by swipe") } },
            retry = { if (swiped) null else "by swipe (${scroll(svc, id, direction, swipe = true)})" },
            nothingNote = " Nothing moved; the list may already be at its end. Call read_screen before acting again.",
        )
    }

    suspend fun scroll(svc: AtomAccessibilityService, id: String?, direction: String, swipe: Boolean = false): String {
        val plan = withContext(ui) {
            withBag { bag ->
                val start = if (id != null) {
                    resolve(svc, id)
                } else {
                    val root = bag.add(svc.rootInActiveWindow) ?: throw UiError("No window to scroll. Call read_screen.")
                    largestScrollable(root, bag)
                }
                val target = start?.let { selfOrAncestor(it, bag) { n -> n.isScrollable } }
                if (target == null) {
                    return@withBag ScrollPlan(gestureIn = start?.box() ?: screenBox(svc), done = "Scrolled $direction by swipe")
                }
                val directional = when (direction) {
                    "up" -> AccessibilityAction.ACTION_SCROLL_UP
                    "down" -> AccessibilityAction.ACTION_SCROLL_DOWN
                    "left" -> AccessibilityAction.ACTION_SCROLL_LEFT
                    else -> AccessibilityAction.ACTION_SCROLL_RIGHT
                }
                val generic = if (direction == "down" || direction == "right") {
                    AccessibilityAction.ACTION_SCROLL_FORWARD
                } else {
                    AccessibilityAction.ACTION_SCROLL_BACKWARD
                }
                val offered = target.actionList.map { it.id }
                val action = when {
                    directional.id in offered -> directional
                    generic.id in offered -> generic
                    else -> null
                }
                val label = target.shortLabel()
                when {
                    action == null || swipe -> ScrollPlan(gestureIn = target.box(), done = "Scrolled$label $direction by swipe")
                    target.performAction(action.id) -> ScrollPlan(done = "Scrolled$label $direction")
                    else -> throw UiError("Cannot scroll $direction any further (already at the end).")
                }
            }
        }
        plan.gestureIn?.let { area ->
            val a = area.clampTo(screenBox(svc))
            val (x1, y1, x2, y2) = swipeFor(direction, a)
            val path = Path().apply {
                moveTo(x1.toFloat(), y1.toFloat())
                lineTo(x2.toFloat(), y2.toFloat())
            }
            if (!gesture(svc, path, 350)) throw UiError("The scroll gesture was rejected.")
        }
        return plan.done
    }

    private class ScrollPlan(val done: String, val gestureIn: Box? = null)

    /** Finger path for scrolling content in [direction]: the finger moves the opposite way. */
    private fun swipeFor(direction: String, a: Box): List<Int> {
        val l = a.left + a.width / 5
        val r = a.right - a.width / 5
        val t = a.top + a.height / 5
        val b = a.bottom - a.height / 5
        return when (direction) {
            "down" -> listOf(a.centerX, b, a.centerX, t)
            "up" -> listOf(a.centerX, t, a.centerX, b)
            "right" -> listOf(r, a.centerY, l, a.centerY)
            else -> listOf(l, a.centerY, r, a.centerY)
        }
    }

    private fun largestScrollable(root: AccessibilityNodeInfo, bag: NodeBag): AccessibilityNodeInfo? {
        var best: AccessibilityNodeInfo? = null
        var bestArea = 0L
        val queue = ArrayDeque<AccessibilityNodeInfo>().apply { add(root) }
        var visited = 0
        while (queue.isNotEmpty() && visited++ < MAX_NODES) {
            val cur = queue.removeFirst()
            if (cur.isScrollable && cur.isVisibleToUser) {
                val b = cur.box()
                val area = b.width.toLong() * b.height
                if (area > bestArea) {
                    best = cur
                    bestArea = area
                }
            }
            if (cur.isVisibleToUser) for (i in 0 until cur.childCount) bag.add(cur.getChild(i))?.let(queue::add)
        }
        return best
    }

    fun globalAction(svc: AccessibilityService, name: String): String {
        val action = when (name) {
            "back" -> AccessibilityService.GLOBAL_ACTION_BACK
            "home" -> AccessibilityService.GLOBAL_ACTION_HOME
            "recents" -> AccessibilityService.GLOBAL_ACTION_RECENTS
            "notifications" -> AccessibilityService.GLOBAL_ACTION_NOTIFICATIONS
            "quick_settings" -> AccessibilityService.GLOBAL_ACTION_QUICK_SETTINGS
            "lock_screen" -> AccessibilityService.GLOBAL_ACTION_LOCK_SCREEN
            else -> throw UiError("Unknown action '$name'. Use back, home, recents, notifications, quick_settings or lock_screen.")
        }
        if (!svc.performGlobalAction(action)) throw UiError("The system refused global action '$name'.")
        return "Performed $name"
    }

    /**
     * Waits for the screen to settle and formats the outcome every action returns: "done" when the screen visibly
     * reacted (or the expected app is in front), "submitted, unconfirmed" when nothing observable changed.
     */
    suspend fun outcome(svc: AccessibilityService, done: String, expectPackage: String? = null, verified: Boolean? = null): ToolResult {
        val settle = Accessibility.settle.awaitSettleDetailed(capMs = Pace.settleCap)
        var fg = foreground(svc)
        if (expectPackage != null && fg != expectPackage && Accessibility.taskActive) {
            fg = awaitForeground(svc, expectPackage, 4_000) ?: foreground(svc)
        }
        val state = if (settle.settled) "screen settled" else "screen still changing after ${Pace.capText}"
        val result = when {
            verified == false -> "submitted, unconfirmed"
            expectPackage != null -> if (fg == expectPackage) "done" else "submitted, unconfirmed"
            verified == true -> "done"
            !Accessibility.taskActive -> "done"
            settle.changed -> "done"
            else -> "submitted, unconfirmed"
        }
        val note = when {
            expectPackage != null && fg == expectPackage -> " The $expectPackage window was seen."
            expectPackage != null -> " The $expectPackage window was not seen; it may still be loading, or another screen is in front. Call read_screen."
            result != "done" -> " Nothing visibly changed; call read_screen to check before acting again."
            else -> ""
        }
        return ToolResult(
            "Outcome: $result. $done; $state; foreground: $fg.$note",
            outcome = if (result == "done") ActionOutcome.Confirmed else ActionOutcome.Unconfirmed,
        )
    }

    /**
     * Runs [action] and checks it the cheap way: a reading of the apps on screen before and after ([reading]). When
     * nothing at all happened (same content, no event from an app), [retry] gets one go (it returns what it did, or
     * null when there is no other way) and is checked the same way. Reports "done" only for a visible change.
     */
    suspend fun checked(
        svc: AtomAccessibilityService,
        action: suspend () -> String,
        retry: (suspend () -> String?)? = null,
        nothingNote: String = " Nothing visibly changed; call read_screen to check before acting again.",
        /**
         * Only what apps show counts (their windows, a keyboard, a dialog): the status bar, the notification shade and
         * the navigation bar change on their own. False for system actions, whose effect is exactly there.
         */
        appsOnly: Boolean = true,
        /** Where the action is aimed (a tapped element), found before the screen is read; null: the app in front. */
        target: (suspend () -> Aim)? = null,
    ): ToolResult {
        // The look before must be steady: an app still coming to the front or loading (on a slow phone well after the
        // last action reported settled) would read as this action's effect. Two looks a quiet moment apart must agree
        // on what would count; until they do (at most STEADY_CAP_MS), the action waits.
        val steadyBy = System.nanoTime() / 1_000_000 + Pace.steadyCap
        var aim = target?.invoke()
        var before = reading(svc, appsOnly, aim?.window)
        var steady = false
        while (true) {
            Accessibility.settle.awaitSettleDetailed(initialQuietMs = Pace.steady, capMs = Pace.settleCap)
            val nextAim = target?.invoke()
            val next = reading(svc, appsOnly, before?.target ?: nextAim?.window)
            steady = nextAim?.box == aim?.box && ActionCheck.steady(before, next, nextAim?.box)
            aim = nextAim
            before = next
            if (steady || System.nanoTime() / 1_000_000 > steadyBy) break
        }
        // Window events from the shade or the status bar (the shade still closing after open_app) are not the app's
        // reaction, unless the action is aimed there.
        val ignored = if (appsOnly && before?.onSystem != true) ActionCheck.SYSTEM_UI else emptySet()
        var done = action()
        // A slow phone can take a second or two to show the first sign of a reaction (a new page starting).
        var settle = Accessibility.settle.awaitSettleDetailed(initialQuietMs = Pace.react, capMs = Pace.settleCap)
        var seen = look(svc, appsOnly, before, aim, settle.changedApart(ignored), ignored)
        if (steady && seen.nothing && retry != null) {
            val again = retry()
            if (again != null) {
                settle = Accessibility.settle.awaitSettleDetailed(initialQuietMs = Pace.react, capMs = Pace.settleCap)
                seen = look(svc, appsOnly, before, aim, settle.changedApart(ignored), ignored)
                done = ActionCheck.describeRetry(done, again, seen.confirmed)
            }
        }
        val fg = foreground(svc)
        val state = if (settle.settled) "screen settled" else "screen still changing after ${Pace.capText}"
        // A screen that never held still before the action: what changed cannot be told apart from what it was doing
        // anyway, so nothing is reported done (nor tried again: the action may have worked).
        val outcome = if (steady) ActionCheck.outcomeOf(seen) else ActionOutcome.Unconfirmed
        val result = if (outcome == ActionOutcome.Confirmed) "done" else "submitted, unconfirmed"
        val elsewhere = seen.diff?.elsewhere.orEmpty()
        val note = when {
            outcome == ActionOutcome.Confirmed -> seen.diff?.why?.let { " Seen: $it." }.orEmpty()
            !steady -> " The screen was still changing before the action, so its effect could not be told apart; call " +
                "read_screen to check before acting again."
            elsewhere.isNotEmpty() -> " Only other text on the screen changed (" + elsewhere.joinToString(", ") { "\"${it.take(40)}\"" } +
                "), which the app may have updated on its own; call read_screen to check before acting again."
            seen.diff?.other == true -> " Only other parts of the screen changed, which the app may have done on its own; call " +
                "read_screen to check before acting again."
            else -> nothingNote
        }
        return ToolResult("Outcome: $result. $done; $state; foreground: $fg.$note", outcome = outcome)
    }

    /**
     * The look after an action, compared with [before]. When it shows nothing at all, one more look a quiet moment
     * later, so a reaction that is only just starting is not taken for none (and the action is not repeated over it).
     */
    private suspend fun look(
        svc: AccessibilityService,
        appsOnly: Boolean,
        before: ActionCheck.Reading?,
        aim: Aim?,
        events: Boolean,
        ignored: Set<String>,
    ): ActionCheck.Seen {
        val seen = ActionCheck.seen(before, reading(svc, appsOnly, before?.target), events, aim?.box)
        if (!seen.nothing) return seen
        val more = Accessibility.settle.awaitSettleDetailed(initialQuietMs = Pace.steady, capMs = Pace.settleCap).changedApart(ignored)
        return ActionCheck.seen(before, reading(svc, appsOnly, before?.target), events || more, aim?.box)
    }

    /**
     * The waits of a checked action: how long the screen must be quiet between the two looks before it ([steady]) and
     * how long it may take to get so ([steadyCap]), how long its first visible reaction may take ([react]: a new page
     * starting on a slow phone), and the longest any one wait for a settled screen lasts ([settleCap]). A spoken
     * request ([PhonePace.quick]) waits less: the user is waiting in real time.
     */
    private object Pace {
        val steady: Long get() = if (PhonePace.quick) 250L else 600L
        val steadyCap: Long get() = if (PhonePace.quick) 1_200L else 3_000L
        val react: Long get() = if (PhonePace.quick) 1_000L else 2_500L
        val settleCap: Long get() = if (PhonePace.quick) 1_500L else 3_000L
        val capText: String get() = if (PhonePace.quick) "1.5s" else "3s"
    }

    /**
     * What [checked] compares. With [appsOnly]: the app windows (see [ActionCheck.Reading]) and the content of window
     * [target] (the window a tapped element is in, read from there even while another window is the active one: the
     * shade closing, an app coming to the front), else of the active window, else of the topmost app window. Without:
     * the whole screen as [screenSignature] reads it. Null when nothing can be read. Keeps no node.
     */
    suspend fun reading(svc: AccessibilityService, appsOnly: Boolean = true, target: Int? = null): ActionCheck.Reading? = withContext(ui) {
        // The whole screen as one node: any change in it counts.
        if (!appsOnly) {
            return@withContext screenSignature(svc)?.let { ActionCheck.Reading(emptyMap(), null, listOf(ActionCheck.Node(it, "", Box(0, 0, 0, 0)))) }
        }
        val windows = runCatching { svc.windows }.getOrDefault(emptyList())
        try {
            if (windows.isEmpty()) return@withContext null
            withBag { bag ->
                val apps = LinkedHashMap<Int, Long>()
                val roots = HashMap<Int, AccessibilityNodeInfo>()
                val system = HashSet<Int>()
                var active: Int? = null
                var top: AccessibilityWindowInfo? = null
                for (w in windows) {
                    // ATOM's own windows (the run capsule, the glow, the bubble) change while it works: never counted.
                    if (w.type == AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY) continue
                    val root = bag.add(w.root)
                    if (root?.packageName?.toString() == svc.packageName) continue
                    // The system's windows (status bar, shade, navigation bar) change on their own: they are not app
                    // windows, and their content counts only when the action is aimed there (a tile in the open shade).
                    if (w.type == AccessibilityWindowInfo.TYPE_SYSTEM) {
                        system += w.id
                    } else {
                        apps[w.id] = ActionCheck.Signature().add(w.type).add(w.title?.toString()).value
                    }
                    if (root != null) roots[w.id] = root
                    if (w.isActive) active = w.id
                    val t = top
                    if (w.type == AccessibilityWindowInfo.TYPE_APPLICATION && (t == null || w.layer > t.layer)) top = w
                }
                val pick = target ?: active ?: top?.id
                ActionCheck.Reading(apps, pick, pick?.let { roots[it] }?.let { nodesOf(it, bag) }, onSystem = pick in system)
            }
        } finally {
            windows.forEach { it.release() }
        }
    }

    /**
     * The visible nodes under [root] in order, up to [MAX_NODES]: what places each (class, view id, state, bounds,
     * children) and what it says. Focus counts only on text fields (a tapped field takes it); elsewhere it moves when
     * a window gains focus, which is no reaction.
     */
    private fun nodesOf(root: AccessibilityNodeInfo, bag: NodeBag, focus: Boolean = false): List<ActionCheck.Node> {
        val out = ArrayList<ActionCheck.Node>()
        val r = android.graphics.Rect()
        val queue = ArrayDeque<AccessibilityNodeInfo>().apply { add(root) }
        var visited = 0
        // Each node is a call into the app; an app whose main thread is busy answers each one slowly, so one look
        // could outlast the whole step. Past the budget, the nodes read so far are the look.
        val until = android.os.SystemClock.uptimeMillis() + NODES_BUDGET_MS
        while (queue.isNotEmpty() && visited++ < MAX_NODES && android.os.SystemClock.uptimeMillis() < until) {
            val n = queue.removeFirst()
            if (n.isVisibleToUser) {
                n.getBoundsInScreen(r)
                val shape = ActionCheck.Signature().add(n.className?.toString()).add(n.viewIdResourceName)
                    .add(n.isChecked).add(n.isSelected).add(n.isFocused && (focus || n.isEditable)).add(n.isEnabled).add(n.childCount)
                    .add(r.left).add(r.top).add(r.right).add(r.bottom).value
                val says = n.text?.toString().orEmpty() + ActionCheck.SEP + n.contentDescription?.toString().orEmpty()
                out += ActionCheck.Node(shape, says, Box(r.left, r.top, r.right, r.bottom))
                for (i in 0 until n.childCount) bag.add(n.getChild(i))?.let(queue::add)
            }
        }
        return out
    }

    /**
     * A fingerprint of the whole screen, for system actions (back, home, the shade): the windows (type, layer,
     * bounds, title) and the visible nodes of the active window, up to [MAX_NODES]. Null when nothing can be read.
     * Keeps no node.
     */
    private fun screenSignature(svc: AccessibilityService): Long? {
        val sig = ActionCheck.Signature()
        val windows = runCatching { svc.windows }.getOrDefault(emptyList())
        return try {
            val r = android.graphics.Rect()
            withBag { bag ->
                for (w in windows) {
                    if (w.type == AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY) continue
                    if (bag.add(w.root)?.packageName?.toString() == svc.packageName) continue
                    w.getBoundsInScreen(r)
                    sig.add(w.type).add(w.layer).add(w.isActive).add(w.title?.toString()).add(r.left).add(r.top).add(r.right).add(r.bottom)
                }
            }
            withBag { bag ->
                val root = bag.add(svc.rootInActiveWindow) ?: return@withBag if (windows.isEmpty()) null else sig.value
                nodesOf(root, bag, focus = true).forEach { sig.add(it.shape).add(it.says) }
                sig.value
            }
        } finally {
            windows.forEach { it.release() }
        }
    }

    /** Waits on window events (no polling) until [pkg] is in front; null on timeout. */
    suspend fun awaitForeground(svc: AccessibilityService, pkg: String, timeoutMs: Long): String? =
        kotlinx.coroutines.withTimeoutOrNull(timeoutMs) {
            var seen = Accessibility.settle.events.value
            while (foreground(svc) != pkg) seen = Accessibility.settle.events.first { it != seen }
            pkg
        }
}
