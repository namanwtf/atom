package atom.desktop

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.InfiniteProgressIndicator
import top.yukonga.miuix.kmp.basic.LinearProgressIndicator
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextField
import top.yukonga.miuix.kmp.window.WindowDialog
import java.io.File
import java.time.Instant

/** Ideas for a first task, put in the chat box by "New task". */
internal const val NEW_TASK_DRAFT = "Remind me every day at 9:00 to "

/**
 * The computer's scheduled tasks and reminders, as on the phone's Scheduled Tasks: each with when it runs, how it
 * stands and what it last gave, to run now, pause or delete. New ones are made by asking in the chat.
 */
@Composable
internal fun TasksPane(model: WindowModel, s: WindowModel.State, chrome: Chrome, newTask: () -> Unit) {
    var deleting by remember { mutableStateOf<DesktopTask?>(null) }
    val now = System.currentTimeMillis()
    LargeTitlePane("Tasks", chrome, actions = { MainButton("New task", onClick = newTask, icon = Glyphs.Plus) }) {
        block { Lead("Reminders and jobs ATOM does on this computer at set times.") }
        if (s.tasks.isEmpty()) {
            block {
                EmptyCard(
                    Glyphs.Clock,
                    "No tasks yet",
                    "Ask in the chat, for example: “Every weekday at 8:00, tell me the weather” or “Remind me at 18:00 to call Mum”.",
                )
            }
        } else {
            block { Section("On this computer") }
            block {
                Group {
                    s.tasks.forEach { t ->
                        TaskRow(
                            t,
                            running = t.id in s.runningTasks,
                            now = now,
                            runNow = { model.tasks.runNow(t.id) },
                            pause = { model.tasks.setEnabled(t.id, !t.enabled) },
                            delete = { deleting = t },
                        )
                    }
                }
            }
        }
        if (s.ai == null && s.tasks.any { !it.reminder }) {
            block { Footnote(Glyphs.Warning, "Tasks need an AI. Choose one on the AI page.", Modifier.padding(top = 10.dp)) }
        }
        block {
            Footnote(
                Glyphs.Info,
                "Tasks run only while ATOM is open on this computer. If it was closed at the time, a task runs when ATOM opens again, if it is less than 3 hours late.",
                Modifier.padding(top = 14.dp),
            )
        }
    }
    ConfirmDialog(
        show = deleting != null,
        title = "Delete this task?",
        summary = deleting?.let { "“${it.name}” will not run again." },
        action = "Delete",
        close = { deleting = null },
        confirm = { deleting?.let { model.tasks.delete(it.id) } },
    )
}

@Composable
private fun TaskRow(t: DesktopTask, running: Boolean, now: Long, runNow: () -> Unit, pause: () -> Unit, delete: () -> Unit) {
    // What the last run gave, under the row.
    val last: (@Composable () -> Unit)? = t.lastResult?.let { result ->
        @Composable {
            val at = t.lastRunAt?.let { atom.automation.schedule.ScheduleText.relative(Instant.ofEpochMilli(it), Instant.ofEpochMilli(now)) }
            Row(Modifier.padding(top = 8.dp).clip(RoundedCornerShape(10.dp)).background(Ink.Raised).padding(horizontal = 12.dp, vertical = 8.dp)) {
                Text(
                    listOfNotNull(at, result).joinToString(" · "),
                    style = Type.Small,
                    color = if (t.lastFailed) Ink.AmberText else Ink.Muted,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
    BasicComponent(
        title = t.name,
        summary = t.whenText() + " · " + t.status(running, now),
        startAction = {
            Box(Modifier.padding(end = 14.dp)) {
                val on = t.enabled || running
                GlyphTile(
                    if (t.reminder) Glyphs.Bell else Glyphs.Spark,
                    tint = if (on) Ink.Accent else Ink.Muted,
                    fill = if (on) Ink.AccentSoft else Ink.Raised,
                )
            }
        },
        endActions = {
            if (running) {
                InfiniteProgressIndicator(color = Ink.Muted, size = 16.dp, modifier = Modifier.padding(horizontal = 9.dp))
            } else {
                IconAction(Glyphs.Play, "Run now", runNow)
            }
            if (t.nextRunAt != null || !t.enabled) IconAction(if (t.enabled) Glyphs.Pause else Glyphs.Refresh, if (t.enabled) "Pause" else "Resume", pause)
            IconAction(Glyphs.Trash, "Delete", delete, tint = Ink.Red)
        },
        bottomAction = last,
    )
}

/**
 * What ATOM remembers about the user: one memory, kept on the phone and read here over the link (docs/V5.md, step 6),
 * to search and to forget an item from.
 */
@Composable
internal fun MemoryPane(model: WindowModel, s: WindowModel.State, chrome: Chrome, linkPhone: () -> Unit) {
    LaunchedEffect(Unit) { model.loadMemory() }
    val m = s.memory
    var query by remember { mutableStateOf("") }
    var forgetting by remember { mutableStateOf<PhoneMemory.Item?>(null) }
    LargeTitlePane(
        "Memory",
        chrome,
        actions = { SoftButton("Refresh", onClick = { model.loadMemory() }, enabled = !m.loading, icon = Glyphs.Refresh) },
    ) {
        block { Lead("What ATOM remembers about you, so it can help you better.") }
        when (m.problem) {
            WindowModel.MemoryProblem.NoPhone -> block {
                EmptyCard(
                    Glyphs.Memory,
                    "Memory lives on your phone",
                    "So your phone and this computer share one memory. Link your phone to see it here.",
                    action = "Link a phone",
                    onAction = linkPhone,
                )
            }
            WindowModel.MemoryProblem.Away -> block {
                EmptyCard(Glyphs.Phone, "Your phone is not connected", "Open ATOM on your phone. Both need the same Wi-Fi.", "Try again") { model.loadMemory() }
            }
            WindowModel.MemoryProblem.NotShared -> block {
                EmptyCard(
                    Glyphs.Memory,
                    "${m.from ?: "Your phone"} keeps it to itself",
                    "To see it here, open ATOM on the phone, go to **Settings › Linked devices** and switch on **What ATOM remembers about you**.",
                    "Try again",
                ) { model.loadMemory() }
            }
            WindowModel.MemoryProblem.Failed -> block {
                EmptyCard(Glyphs.Warning, "ATOM could not read the memory", m.note ?: "Try again in a moment.", "Try again") { model.loadMemory() }
            }
            null -> Unit
        }
        val items = m.items
        if (m.loading && items == null) {
            block {
                Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                    InfiniteProgressIndicator(color = Ink.Muted, size = 16.dp)
                    Spacer(Modifier.width(10.dp))
                    Text("Reading your phone's memory…", style = Type.Summary, color = Ink.Muted)
                }
            }
        }
        if (items != null) {
            block { SharedWith(m.from ?: "your phone") }
            if (items.isEmpty()) {
                block {
                    EmptyCard(Glyphs.Memory, "Nothing saved yet", "Tell ATOM in the chat, for example: “Remember that I like short answers.”")
                }
            } else {
                block { SearchField(query, { query = it }, "Search memory", Modifier.padding(top = 16.dp)) }
                val found = PhoneMemory.search(items, query)
                if (found.isEmpty()) {
                    block { Footnote(Glyphs.Search, "Nothing matches “${query.trim()}”.", Modifier.padding(top = 14.dp)) }
                }
                found.groupBy { it.section ?: "Other" }.forEach { (section, list) ->
                    block { Section(if (section == "Engram") "In Engram" else section) }
                    block {
                        Group {
                            list.forEach { item ->
                                BasicComponent(
                                    title = item.text,
                                    endActions = {
                                        if (m.canForget && item.line != null) LinkButton("Forget", onClick = { forgetting = item }, color = Ink.Red)
                                    },
                                )
                            }
                        }
                    }
                }
                if (!m.canForget) {
                    block { Footnote(Glyphs.Info, "To forget something from here, update ATOM on your phone. You can also forget it on the phone.", Modifier.padding(top = 12.dp)) }
                }
            }
        }
        m.note?.takeIf { m.problem == null }?.let { note -> block { Footnote(Glyphs.Info, note, Modifier.padding(top = 12.dp)) } }
    }
    ConfirmDialog(
        show = forgetting != null,
        title = "Forget this?",
        summary = forgetting?.let { "ATOM will no longer remember “${it.text}”, on your phone and here." },
        action = "Forget",
        close = { forgetting = null },
        confirm = { forgetting?.let { model.forgetMemory(it) } },
    )
}

/** One memory for both: which phone keeps it. */
@Composable
private fun SharedWith(phone: String) {
    Group(Modifier.padding(top = 8.dp)) {
        Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
            GlyphTile(Glyphs.Phone, tint = Ink.Green, fill = Ink.GreenSoft, size = 38.dp)
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Text("Shared with $phone", style = Type.RowStrong, color = Ink.Text)
                Text("One memory for both. What you tell ATOM here or on the phone is kept on the phone.", style = Type.Summary, color = Ink.Muted)
            }
        }
    }
}

/** The chats kept from before: open one to carry on, or delete it. */
@Composable
internal fun ChatsPane(model: WindowModel, s: WindowModel.State, chrome: Chrome, openChat: () -> Unit) {
    var query by remember { mutableStateOf("") }
    val now = System.currentTimeMillis()
    LargeTitlePane(
        "Past chats",
        chrome,
        actions = {
            MainButton("New chat", onClick = { model.newChat(); openChat() }, enabled = !s.working, icon = Glyphs.NewChat)
        },
    ) {
        block { Lead("Your earlier chats with ATOM on this computer.") }
        if (s.pastChats.isEmpty()) {
            block { EmptyCard(Glyphs.History, "No past chats yet", "When you start a new chat, the one before is kept here.") }
        } else {
            block { SearchField(query, { query = it }, "Search chats", Modifier.padding(top = 8.dp)) }
            val found = PastChats.search(s.pastChats, query)
            if (found.isEmpty()) {
                block { Footnote(Glyphs.Search, "No chat matches “${query.trim()}”.", Modifier.padding(top = 14.dp)) }
            } else {
                block { Section("Earlier") }
                block {
                    Group {
                        found.forEach { c ->
                            val said = c.lines.count { it.who == "You" }
                            BasicComponent(
                                title = c.title,
                                summary = atom.automation.schedule.ScheduleText.relative(Instant.ofEpochMilli(c.at), Instant.ofEpochMilli(now)) +
                                    " · " + if (said == 1) "1 message" else "$said messages",
                                onClick = if (s.working) null else ({ model.openChat(c.id); openChat() }),
                                startAction = { Box(Modifier.padding(end = 14.dp)) { GlyphTile(Glyphs.Chat) } },
                                endActions = { IconAction(Glyphs.Trash, "Delete", { model.deleteChat(c.id) }, tint = Ink.Red) },
                            )
                        }
                    }
                }
            }
        }
        block { Footnote(Glyphs.Shield, "Chats stay on this computer, in ATOM's own folder.", Modifier.padding(top = 14.dp)) }
    }
}

/**
 * Choosing an offline model: Ollama's models for this computer with their download sizes, the one that suits its
 * memory marked, the download's progress with a way to stop it, and how to get Ollama when it is missing.
 */
@Composable
internal fun OfflineDialog(model: WindowModel, s: WindowModel.State, show: Boolean, close: () -> Unit) {
    val local = s.local
    LaunchedEffect(show) { if (show) model.checkOffline() }
    // Closes by itself once an offline model is in use.
    val before = remember(show) { s.ai }
    LaunchedEffect(s.ai) { if (show && s.ai != before && s.ai?.provider == LocalAi.PROVIDER) close() }
    val free = remember(show) { runCatching { File(System.getProperty("user.home")).usableSpace }.getOrDefault(0L) }
    WindowDialog(
        show = show,
        title = "Offline AI",
        summary = "Free and private: it runs on this computer.",
        onDismissRequest = close,
        largeScreen = true,
        maxWidth = 520.dp,
    ) {
        // Fits a small window: what does not fit scrolls.
        val room = with(LocalDensity.current) { LocalWindowInfo.current.containerSize.height.toDp() } - 190.dp
        Column(
            Modifier.heightIn(max = room.coerceAtLeast(240.dp)).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            when {
                !local.checked -> Row(verticalAlignment = Alignment.CenterVertically) {
                    InfiniteProgressIndicator(color = Ink.Muted, size = 16.dp)
                    Spacer(Modifier.width(10.dp))
                    Text("Looking for Ollama on this computer…", style = Type.Summary, color = Ink.Muted)
                }
                !local.ollama && local.downloading == null -> {
                    Group(color = Ink.Raised, padding = 16.dp) {
                        Text("Get Ollama first", style = Type.RowStrong, color = Ink.Text)
                        Spacer(Modifier.height(4.dp))
                        Text("It is free. Install it, open it, then come back and press Check again.", style = Type.Summary, color = Ink.Muted)
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        MainButton("Get Ollama", onClick = { runCatching { ComputerTools.openOnDesktop(java.net.URI(LocalAi.DOWNLOAD_PAGE)) } }, icon = Glyphs.Download)
                        SoftButton("Check again", onClick = { model.checkOffline() }, icon = Glyphs.Refresh)
                    }
                }
                local.downloading != null -> Unit
                else -> {
                    val best = LocalAi.recommended(local.memoryGb)
                    LocalAi.CHOICES.forEach { c ->
                        val have = local.installed.any { it.name == c.model }
                        ModelRow(
                            title = "${c.title} · ${c.model}",
                            detail = (if (have) "On this computer" else "About ${c.gb} GB download") + " · " + c.note,
                            badge = if (c == best) "Best for this computer" else null,
                            primary = c == best,
                            busy = local.downloading == c.model,
                            enabled = local.downloading == null,
                            room = have || free <= 0 || free > (c.gb * 1e9).toLong() + 500_000_000L,
                        ) { model.useOfflineModel(c.model) }
                    }
                    val others = local.installed.filter { i -> LocalAi.CHOICES.none { it.model == i.name } }
                    others.take(4).forEach { i ->
                        ModelRow(
                            title = i.name,
                            detail = "On this computer · ${LocalAi.size(i.bytes)}",
                            badge = null,
                            primary = false,
                            busy = local.downloading == i.name,
                            enabled = local.downloading == null,
                            room = true,
                        ) { model.useOfflineModel(i.name) }
                    }
                }
            }
            local.downloading?.let { name ->
                Group(color = Ink.Raised, padding = 16.dp) {
                    val fraction = if (local.total > 0) (local.done.toFloat() / local.total).coerceIn(0f, 1f) else 0f
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text("Downloading $name", style = Type.RowStrong, color = Ink.Text)
                            Text(
                                if (local.total > 0) "${LocalAi.size(local.done)} of ${LocalAi.size(local.total)} · ${(fraction * 100).toInt()}%" else "Starting…",
                                style = Type.Summary, color = Ink.Muted,
                            )
                        }
                        Spacer(Modifier.width(12.dp))
                        SoftButton("Stop", onClick = { model.stopOfflineDownload() })
                    }
                    Spacer(Modifier.height(12.dp))
                    LinearProgressIndicator(progress = { fraction }, modifier = Modifier.fillMaxWidth())
                    Spacer(Modifier.height(10.dp))
                    Text("You can close this. The download goes on while ATOM is open.", style = Type.Small, color = Ink.Muted)
                }
            }
            local.note?.let { Text(it, style = Type.Summary, color = if (it == LocalAi.STOPPED) Ink.Muted else Ink.Red, modifier = Modifier.padding(horizontal = 4.dp)) }
            Row(Modifier.fillMaxWidth().padding(start = 4.dp, top = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                if (local.memoryGb != null) {
                    Icon(Glyphs.Chip, null, Modifier.size(15.dp), tint = Ink.Faint)
                    Spacer(Modifier.width(8.dp))
                    Text("This computer has ${local.memoryGb} GB of memory.", style = Type.Small, color = Ink.Muted, modifier = Modifier.weight(1f))
                } else {
                    Spacer(Modifier.weight(1f))
                }
                SoftButton("Close", onClick = close)
            }
        }
    }
}

@Composable
private fun ModelRow(title: String, detail: String, badge: String?, primary: Boolean, busy: Boolean, enabled: Boolean, room: Boolean, use: () -> Unit) {
    Group(color = Ink.Raised) {
        Row(Modifier.padding(start = 16.dp, end = 12.dp, top = 10.dp, bottom = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(title, style = Type.RowStrong, color = Ink.Text)
                    badge?.let {
                        Spacer(Modifier.width(8.dp))
                        Text(it, style = Type.Small, color = Ink.Green, modifier = Modifier.clip(RoundedCornerShape(6.dp)).background(Ink.GreenSoft).padding(horizontal = 6.dp, vertical = 1.dp))
                    }
                }
                Text(if (room) detail else "Not enough free space for this one.", style = Type.Summary, color = if (room) Ink.Muted else Ink.AmberText)
            }
            Spacer(Modifier.width(12.dp))
            if (busy) {
                InfiniteProgressIndicator(color = Ink.Muted, size = 18.dp)
            } else if (primary) {
                MainButton("Use", onClick = use, enabled = enabled && room)
            } else {
                SoftButton("Use", onClick = use, enabled = enabled && room)
            }
        }
    }
}

/** A card for a page with nothing to list yet: a glyph, a title, a line and maybe one button. */
@Composable
internal fun EmptyCard(icon: ImageVector, title: String, text: String, action: String? = null, onAction: (() -> Unit)? = null) {
    Group(Modifier.padding(top = 12.dp)) {
        Row(Modifier.padding(18.dp), verticalAlignment = Alignment.CenterVertically) {
            GlyphTile(icon, tint = Ink.Muted, fill = Ink.Raised, size = 42.dp)
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Text(title, style = Type.RowStrong, color = Ink.Text)
                Spacer(Modifier.height(2.dp))
                Text(bolded(text), style = Type.Summary, color = Ink.Muted)
            }
            if (action != null && onAction != null) {
                Spacer(Modifier.width(12.dp))
                SoftButton(action, onClick = onAction)
            }
        }
    }
}

/** A search box with a magnifier. */
@Composable
internal fun SearchField(value: String, change: (String) -> Unit, label: String, modifier: Modifier = Modifier) {
    TextField(
        value = value,
        onValueChange = change,
        label = label,
        useLabelAsPlaceholder = true,
        singleLine = true,
        leadingIcon = { Icon(Glyphs.Search, null, Modifier.padding(start = 14.dp, end = 6.dp).size(18.dp), tint = Ink.Faint) },
        modifier = modifier.fillMaxWidth(),
    )
}

/** A small round action with a glyph, for the end of a row. */
@Composable
internal fun IconAction(icon: ImageVector, label: String, onClick: () -> Unit, tint: Color = Ink.Muted) {
    val hover = remember { MutableInteractionSource() }
    val hovered by hover.collectIsHoveredAsState()
    Box(
        Modifier.size(34.dp).clip(CircleShape).background(if (hovered) Ink.Hover else Color.Transparent).hoverable(hover)
            .clickable(onClickLabel = label, onClick = onClick).pointerHoverIcon(PointerIcon.Hand),
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, label, Modifier.size(18.dp), tint = tint)
    }
}

/** Asks before something that cannot be undone. */
@Composable
internal fun ConfirmDialog(show: Boolean, title: String, summary: String?, action: String, close: () -> Unit, confirm: () -> Unit) {
    WindowDialog(show = show, title = title, summary = summary, onDismissRequest = close, largeScreen = true, maxWidth = 420.dp) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            SoftButton("Cancel", onClick = close, modifier = Modifier.weight(1f))
            MainButton(action, onClick = { confirm(); close() }, modifier = Modifier.weight(1f))
        }
    }
}
