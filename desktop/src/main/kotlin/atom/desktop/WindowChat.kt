package atom.desktop

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.draganddrop.dragAndDropTarget
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.draganddrop.DragAndDropEvent
import androidx.compose.ui.draganddrop.DragAndDropTarget
import androidx.compose.ui.draganddrop.awtTransferable
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isMetaPressed
import java.awt.FileDialog
import java.awt.Frame
import java.awt.Toolkit
import java.awt.datatransfer.DataFlavor
import java.awt.datatransfer.Transferable
import java.awt.image.BufferedImage
import java.io.File
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.chrisbanes.haze.hazeSource
import dev.chrisbanes.haze.rememberHazeState
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.VerticalScrollBar
import top.yukonga.miuix.kmp.basic.rememberScrollBarAdapter
import top.yukonga.miuix.kmp.interfaces.ExperimentalScrollBarApi

/** Prompts that show what ATOM can do; a click puts one in the box. */
private val Examples = listOf(
    "How much battery does my phone have?",
    "What's on my calendar today?",
    "Turn on Do Not Disturb on my phone",
    "Find the biggest files in my Downloads",
)

/** The chat's reading width: lines longer than this are hard to follow. */
private val ChatWidth = 760.dp

/**
 * The chat: the user's words and ATOM's answers as bubbles, what ATOM did on the phone as quiet steps, notes in the
 * middle, ATOM's question before a risky step as a card above the box, and the box itself (Enter sends, Shift+Enter
 * starts a new line). The top bar and the box are frosted glass: the chat scrolls under them, blurred.
 */
@OptIn(ExperimentalScrollBarApi::class, ExperimentalFoundationApi::class, ExperimentalComposeUiApi::class)
@Composable
internal fun ChatPane(model: WindowModel, s: WindowModel.State, chrome: Chrome, chooseAi: () -> Unit, linkPhone: () -> Unit) {
    var input by remember { mutableStateOf(TextFieldValue("")) }
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
    // Words from another place (a task to make): into the box, ready to finish and send.
    LaunchedEffect(s.draft) {
        val d = s.draft ?: return@LaunchedEffect
        input = TextFieldValue(d, TextRange(d.length))
        model.draft(null)
        runCatching { focus.requestFocus() }
    }
    // Spoken words: added after what is typed, ready to read over and send.
    LaunchedEffect(s.spoken) {
        val w = s.spoken ?: return@LaunchedEffect
        val typed = input.text.trimEnd()
        val text = if (typed.isEmpty()) w else "$typed $w"
        input = TextFieldValue(text, TextRange(text.length))
        model.spokenTaken()
        runCatching { focus.requestFocus() }
    }
    val voice by model.voice.state.collectAsState()
    val list = rememberLazyListState()
    val rows = s.lines.size + if (s.working) 1 else 0
    LaunchedEffect(rows) { if (rows > 0) list.animateScrollToItem(rows - 1) }
    val send = send@{
        if (s.working || (input.text.isBlank() && s.files.isEmpty())) return@send
        if (s.ai == null) {
            chooseAi()
            return@send
        }
        model.send(input.text)
        input = TextFieldValue("")
    }
    val glass = rememberHazeState()
    val density = LocalDensity.current
    var barHeight by remember { mutableIntStateOf(0) }
    var dockHeight by remember { mutableIntStateOf(0) }
    val top = with(density) { barHeight.toDp() }
    val bottom = with(density) { dockHeight.toDp() }
    // Files dragged over the window: a frame says they can be dropped; dropped, they wait in the box.
    var dragging by remember { mutableStateOf(false) }
    val drop = remember(model) {
        object : DragAndDropTarget {
            override fun onEntered(event: DragAndDropEvent) { dragging = true }
            override fun onExited(event: DragAndDropEvent) { dragging = false }
            override fun onEnded(event: DragAndDropEvent) { dragging = false }
            override fun onDrop(event: DragAndDropEvent): Boolean {
                dragging = false
                val files = droppedFiles(event.awtTransferable)
                if (files.isEmpty()) return false
                model.attach(files)
                runCatching { focus.requestFocus() }
                return true
            }
        }
    }
    Box(
        Modifier.fillMaxSize().dragAndDropTarget(
            shouldStartDragAndDrop = { e -> e.awtTransferable.isDataFlavorSupported(DataFlavor.javaFileListFlavor) },
            target = drop,
        ),
    ) {
        Box(Modifier.fillMaxSize().hazeSource(glass)) {
            if (s.lines.isEmpty() && !s.working) {
                EmptyChat(s, top, bottom, chooseAi, linkPhone) {
                    input = TextFieldValue(it, TextRange(it.length))
                    runCatching { focus.requestFocus() }
                }
            } else {
                LazyColumn(
                    Modifier.fillMaxSize(),
                    state = list,
                    horizontalAlignment = Alignment.CenterHorizontally,
                    contentPadding = PaddingValues(start = 32.dp, end = 32.dp, top = top + 16.dp, bottom = bottom + 16.dp),
                ) {
                    itemsIndexed(s.lines) { i, line ->
                        val before = s.lines.getOrNull(i - 1)?.who
                        val gap = when {
                            i == 0 -> 0.dp
                            line.who == WindowModel.Who.Step && (before == WindowModel.Who.Step || before == WindowModel.Who.You) -> 6.dp
                            else -> 18.dp
                        }
                        Box(Modifier.widthIn(max = ChatWidth).fillMaxWidth().padding(top = gap)) { Line(line) }
                    }
                    if (s.working) {
                        item { Box(Modifier.widthIn(max = ChatWidth).fillMaxWidth().padding(top = 18.dp)) { Working() } }
                    }
                }
            }
        }
        if (s.lines.isNotEmpty() || s.working) {
            VerticalScrollBar(
                rememberScrollBarAdapter(list),
                Modifier.align(Alignment.CenterEnd).fillMaxHeight().padding(top = top + 4.dp, bottom = bottom + 4.dp, end = 2.dp),
            )
        }
        // The top bar: the place's name and a fresh start.
        Row(
            Modifier.fillMaxWidth().onSizeChanged { barHeight = it.height }.frosted(glass).hairline()
                .padding(start = 28.dp, end = 20.dp, top = chrome.top).height(56.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("Chat", style = Type.Title, color = Ink.Text, modifier = Modifier.weight(1f))
            // ATOM Live: talk or type while ATOM uses this computer, or shows you where to click.
            model.startLive?.let { live ->
                SoftButton("Live", onClick = live, icon = Glyphs.Spark)
                if (s.lines.isNotEmpty()) Spacer(Modifier.width(8.dp))
            }
            if (s.lines.isNotEmpty()) SoftButton("New chat", onClick = { model.newChat() }, enabled = !s.working, icon = Glyphs.NewChat)
        }
        // The dock: ATOM's question, when it asks, and the box.
        Column(
            Modifier.align(Alignment.BottomCenter).fillMaxWidth().onSizeChanged { dockHeight = it.height }.frosted(glass).hairline(top = true)
                .padding(horizontal = 32.dp).padding(top = 12.dp, bottom = 10.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            s.question?.let { q ->
                Box(Modifier.widthIn(max = ChatWidth).fillMaxWidth().padding(bottom = 12.dp)) { Approval(q.action, model::answer) }
            }
            Composer(
                input, { input = it }, send, s.working, focus, Modifier.widthIn(max = ChatWidth).fillMaxWidth(),
                files = s.files,
                attach = { pickFiles().takeIf { it.isNotEmpty() }?.let(model::attach) },
                detach = model::detach,
                paste = { pasteFromClipboard(model) },
                voice = voice,
                speak = model::speak,
            )
            Spacer(Modifier.height(7.dp))
            Text("Enter sends · Shift+Enter starts a new line · Drop files or paste a picture · Tap the microphone to speak", style = Type.Small, color = Ink.Faint)
        }
        if (dragging) DropFrame()
    }
}

/**
 * The microphone button: quiet when idle, filled while listening (brighter while a voice is heard), faint while the
 * words are written down.
 */
@Composable
private fun MicButton(voice: ChatVoice.State, speak: () -> Unit) {
    val listening = voice.phase == ChatVoice.Phase.Listening
    val writing = voice.phase == ChatVoice.Phase.Writing
    val fill = when {
        listening && voice.hearing -> Ink.Accent
        listening -> Ink.AccentSoft
        else -> Color.Transparent
    }
    val tint = when {
        listening && voice.hearing -> Ink.OnAccent
        listening -> Ink.Accent
        writing -> Ink.Faint
        else -> Ink.Muted
    }
    Box(
        Modifier.size(38.dp).clip(CircleShape).background(fill).clickable(enabled = !writing, onClick = speak)
            .pointerHoverIcon(if (writing) PointerIcon.Default else PointerIcon.Hand),
        contentAlignment = Alignment.Center,
    ) {
        Icon(Glyphs.Mic, if (listening) "Stop listening" else "Speak your message", Modifier.size(19.dp), tint = tint)
    }
}

/** The frame over the chat while files are dragged onto it. */
@Composable
private fun DropFrame() {
    val shape = RoundedCornerShape(20.dp)
    Box(
        Modifier.fillMaxSize().padding(14.dp).clip(shape).background(Ink.AccentSoft.copy(alpha = 0.55f)).border(2.dp, Ink.Accent, shape),
        contentAlignment = Alignment.Center,
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Icon(Glyphs.Clip, null, Modifier.size(34.dp), tint = Ink.Accent)
            Spacer(Modifier.height(10.dp))
            Text("Drop to add to your message", style = Type.RowStrong, color = Ink.Text)
            Spacer(Modifier.height(4.dp))
            Text("Pictures, text files and documents. Nothing is sent until you press Enter.", style = Type.Summary, color = Ink.Muted)
        }
    }
}

/** The files in a drop, or none when it carries something else. */
internal fun droppedFiles(t: Transferable): List<File> = runCatching {
    if (!t.isDataFlavorSupported(DataFlavor.javaFileListFlavor)) return emptyList()
    (t.getTransferData(DataFlavor.javaFileListFlavor) as? List<*>).orEmpty().filterIsInstance<File>()
}.getOrDefault(emptyList())

/** The system's file picker, several files at once; empty when the user cancels. */
private fun pickFiles(): List<File> = runCatching {
    val dialog = FileDialog(null as Frame?, "Add files to your message", FileDialog.LOAD).apply { isMultipleMode = true }
    dialog.isVisible = true
    dialog.files.toList()
}.getOrDefault(emptyList())

/**
 * A paste that carries a picture or files (a screenshot, files copied in Finder or Explorer) adds them to the
 * message; true when it did, so the box does not also paste their name. Plain text pastes as usual.
 */
private fun pasteFromClipboard(model: WindowModel): Boolean = runCatching {
    val clip = Toolkit.getDefaultToolkit().systemClipboard
    when {
        clip.isDataFlavorAvailable(DataFlavor.javaFileListFlavor) -> {
            val files = (clip.getData(DataFlavor.javaFileListFlavor) as? List<*>).orEmpty().filterIsInstance<File>()
            if (files.isEmpty()) false else { model.attach(files); true }
        }
        clip.isDataFlavorAvailable(DataFlavor.imageFlavor) -> {
            val picture = clip.getData(DataFlavor.imageFlavor) as? java.awt.Image ?: return@runCatching false
            model.attachPicture(toBuffered(picture))
            true
        }
        else -> false
    }
}.getOrDefault(false)

private fun toBuffered(picture: java.awt.Image): BufferedImage {
    if (picture is BufferedImage) return picture
    val w = picture.getWidth(null).coerceAtLeast(1)
    val h = picture.getHeight(null).coerceAtLeast(1)
    return BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB).also { b ->
        val g = b.createGraphics()
        try { g.drawImage(picture, 0, 0, null) } finally { g.dispose() }
    }
}

/** A file waiting to go with the message: its kind, its name, and a cross to take it off. */
@Composable
private fun FileChip(file: ChatFile, remove: () -> Unit) {
    val shape = RoundedCornerShape(12.dp)
    Row(
        Modifier.clip(shape).background(Ink.Raised).border(1.dp, Ink.Edge, shape).padding(start = 10.dp, end = 4.dp, top = 5.dp, bottom = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(if (file.kind == ChatFile.Kind.Picture) Glyphs.Picture else Glyphs.File, null, Modifier.size(16.dp), tint = Ink.Muted)
        Spacer(Modifier.width(6.dp))
        Text(file.name, style = Type.Summary, color = Ink.Text, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.widthIn(max = 200.dp))
        Box(
            Modifier.padding(start = 2.dp).size(24.dp).clip(CircleShape).clickable(onClick = remove).pointerHoverIcon(PointerIcon.Hand),
            contentAlignment = Alignment.Center,
        ) {
            Icon(Glyphs.Close, "Remove ${file.name}", Modifier.size(14.dp), tint = Ink.Muted)
        }
    }
}

@Composable
private fun EmptyChat(
    s: WindowModel.State,
    top: androidx.compose.ui.unit.Dp,
    bottom: androidx.compose.ui.unit.Dp,
    chooseAi: () -> Unit,
    linkPhone: () -> Unit,
    pick: (String) -> Unit,
) {
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val visible = maxHeight
        ScrollArea(Modifier.fillMaxSize()) {
            Box(Modifier.fillMaxWidth().heightIn(min = visible).padding(top = top, bottom = bottom), contentAlignment = Alignment.Center) {
                Column(
                    Modifier.widthIn(max = 640.dp).fillMaxWidth().padding(horizontal = 32.dp, vertical = 20.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Coin(64.dp)
                    Spacer(Modifier.height(18.dp))
                    Text("What should ATOM do?", style = Type.Headline, color = Ink.Text, textAlign = TextAlign.Center)
                    Spacer(Modifier.height(6.dp))
                    Text(
                        "Ask in your own words. ATOM uses your phone and this computer when it needs to.",
                        style = Type.Body, color = Ink.Muted, textAlign = TextAlign.Center,
                    )
                    Spacer(Modifier.height(24.dp))
                    when {
                        s.ai == null -> Hint(Glyphs.Spark, "Choose an AI first, so ATOM can answer.", "Choose an AI", chooseAi)
                        s.phones.isEmpty() -> Hint(Glyphs.Phone, "No phone linked. ATOM can still use this computer.", "Link a phone", linkPhone)
                        else -> Unit
                    }
                    if (s.ai == null || s.phones.isEmpty()) Spacer(Modifier.height(14.dp))
                    Examples.chunked(2).forEach { pair ->
                        Row(Modifier.fillMaxWidth().height(IntrinsicSize.Max).padding(bottom = 12.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            pair.forEach { e -> Example(e, Modifier.weight(1f).fillMaxHeight()) { pick(e) } }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun Hint(icon: ImageVector, text: String, action: String, onClick: () -> Unit) {
    Group {
        Row(Modifier.padding(start = 14.dp, end = 12.dp, top = 12.dp, bottom = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            GlyphTile(icon, tint = Ink.AmberText, fill = Ink.Amber.copy(alpha = 0.16f), size = 34.dp)
            Spacer(Modifier.width(12.dp))
            Text(text, style = Type.Summary, color = Ink.Text, modifier = Modifier.weight(1f))
            Spacer(Modifier.width(12.dp))
            MainButton(action, onClick = onClick)
        }
    }
}

@Composable
private fun Example(text: String, modifier: Modifier, onClick: () -> Unit) {
    val hover = remember { MutableInteractionSource() }
    val hovered by hover.collectIsHoveredAsState()
    Row(
        modifier.clip(RoundedCornerShape(16.dp)).background(Ink.Card).background(if (hovered) Ink.Hover else Color.Transparent)
            .hoverable(hover).clickable(onClick = onClick).pointerHoverIcon(PointerIcon.Hand).padding(16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(text, style = Type.Summary, color = Ink.Text, modifier = Modifier.weight(1f))
        Spacer(Modifier.width(8.dp))
        Icon(Glyphs.Arrow, null, Modifier.size(16.dp), tint = if (hovered) Ink.Accent else Ink.Faint)
    }
}

private val YouShape = RoundedCornerShape(20.dp, 20.dp, 6.dp, 20.dp)
private val AtomShape = RoundedCornerShape(6.dp, 20.dp, 20.dp, 20.dp)

@Composable
private fun Line(line: WindowModel.Line) {
    when (line.who) {
        WindowModel.Who.You -> Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            Box(Modifier.padding(start = 96.dp).clip(YouShape).background(Ink.Accent).padding(horizontal = 16.dp, vertical = 10.dp)) {
                SelectionContainer { Text(line.text, style = Type.Body, color = Ink.OnAccent) }
            }
        }
        WindowModel.Who.Atom -> Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Top) {
            Coin(30.dp)
            Spacer(Modifier.width(10.dp))
            Box(Modifier.padding(end = 64.dp).clip(AtomShape).background(Ink.Card).padding(horizontal = 16.dp, vertical = 10.dp)) {
                SelectionContainer { Text(line.text, style = Type.Body, color = Ink.Text) }
            }
        }
        WindowModel.Who.Step -> Row(Modifier.fillMaxWidth().padding(start = 40.dp), verticalAlignment = Alignment.Top) {
            Box(Modifier.padding(top = 1.dp).size(18.dp).clip(CircleShape).background(Ink.GreenSoft), contentAlignment = Alignment.Center) {
                Icon(Glyphs.Check, null, Modifier.size(11.dp), tint = Ink.Green)
            }
            Spacer(Modifier.width(10.dp))
            SelectionContainer { Text(line.text, style = Type.Summary, color = Ink.Muted) }
        }
        WindowModel.Who.Note -> Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center) {
            Row(
                Modifier.clip(RoundedCornerShape(12.dp)).background(Ink.Raised).padding(horizontal = 14.dp, vertical = 8.dp),
                verticalAlignment = Alignment.Top,
            ) {
                Icon(Glyphs.Info, null, Modifier.padding(top = 1.dp).size(15.dp), tint = Ink.Muted)
                Spacer(Modifier.width(8.dp))
                SelectionContainer { Text(line.text, style = Type.Small, color = Ink.Muted) }
            }
        }
    }
}

/** ATOM is working: its coin and three dots that breathe. */
@Composable
private fun Working() {
    val t = rememberInfiniteTransition()
    val phase by t.animateFloat(0f, 3f, infiniteRepeatable(tween(1200)))
    Row(verticalAlignment = Alignment.CenterVertically) {
        Coin(30.dp)
        Spacer(Modifier.width(10.dp))
        Row(
            Modifier.clip(AtomShape).background(Ink.Card).padding(horizontal = 16.dp, vertical = 13.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            repeat(3) { i ->
                val near = 1f - (kotlin.math.abs(phase - i - 0.5f).coerceAtMost(1.5f) / 1.5f)
                Box(Modifier.padding(horizontal = 2.dp).size(7.dp).alpha(0.3f + 0.7f * near).clip(CircleShape).background(Ink.Accent))
            }
            Spacer(Modifier.width(10.dp))
            Text("Working on it…", style = Type.Summary, color = Ink.Muted)
        }
    }
}

/** ATOM asks before a risky step; nothing happens until the user answers. */
@Composable
private fun Approval(action: String, answer: (Boolean) -> Unit) {
    WarnCard {
        Row(verticalAlignment = Alignment.Top) {
            GlyphTile(Glyphs.Shield, tint = Ink.AmberText, fill = Ink.Amber.copy(alpha = 0.18f), size = 34.dp)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text("ATOM asks first", style = Type.Label, color = Ink.AmberText)
                Text(action, style = Type.Body, color = Ink.Text)
            }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.End)) {
            SoftButton("Don't allow", onClick = { answer(false) })
            MainButton("Allow", onClick = { answer(true) })
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Composer(
    value: TextFieldValue,
    change: (TextFieldValue) -> Unit,
    send: () -> Unit,
    working: Boolean,
    focus: FocusRequester,
    modifier: Modifier,
    files: List<ChatFile> = emptyList(),
    attach: () -> Unit = {},
    detach: (ChatFile) -> Unit = {},
    paste: () -> Boolean = { false },
    voice: ChatVoice.State = ChatVoice.State(),
    speak: () -> Unit = {},
) {
    val text = value.text
    val shape = RoundedCornerShape(24.dp)
    Column(modifier.clip(shape).background(Ink.Card).border(1.dp, Ink.Edge, shape)) {
        if (files.isNotEmpty()) {
            FlowRow(
                Modifier.fillMaxWidth().padding(start = 14.dp, end = 14.dp, top = 10.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                files.forEach { f -> FileChip(f) { detach(f) } }
            }
        }
        Row(
            Modifier.fillMaxWidth().padding(start = 7.dp, end = 7.dp, top = 7.dp, bottom = 7.dp),
            verticalAlignment = Alignment.Bottom,
        ) {
            Box(
                Modifier.size(38.dp).clip(CircleShape).clickable(enabled = !working, onClick = attach).pointerHoverIcon(PointerIcon.Hand),
                contentAlignment = Alignment.Center,
            ) {
                Icon(Glyphs.Clip, "Add files", Modifier.size(19.dp), tint = Ink.Muted)
            }
            Spacer(Modifier.width(6.dp))
            Box(Modifier.weight(1f).heightIn(min = 38.dp).padding(vertical = 8.dp), contentAlignment = Alignment.CenterStart) {
                if (text.isEmpty()) {
                    val hint = when {
                        voice.phase == ChatVoice.Phase.Listening -> "Listening… pause or tap the microphone when you're done"
                        voice.phase == ChatVoice.Phase.Writing -> "Writing down your words…"
                        working -> "ATOM is working…"
                        else -> "Message ATOM"
                    }
                    Text(hint, style = Type.Body, color = Ink.Faint)
                }
                BasicTextField(
                    value = value,
                    onValueChange = change,
                    textStyle = Type.Body.copy(color = Ink.Text),
                    cursorBrush = SolidColor(Ink.Accent),
                    maxLines = 8,
                    modifier = Modifier.fillMaxWidth().focusRequester(focus).onPreviewKeyEvent {
                        when {
                            it.type == KeyEventType.KeyDown && it.key == Key.Enter && !it.isShiftPressed -> { send(); true }
                            it.type == KeyEventType.KeyDown && it.key == Key.V && (it.isMetaPressed || it.isCtrlPressed) -> paste()
                            else -> false
                        }
                    },
                )
            }
            Spacer(Modifier.width(4.dp))
            MicButton(voice, speak)
            Spacer(Modifier.width(4.dp))
            val ready = !working && (text.isNotBlank() || files.isNotEmpty())
            Box(
                Modifier.size(38.dp).clip(CircleShape).background(if (ready) Ink.Accent else Ink.Raised)
                    .clickable(enabled = ready, onClick = send).pointerHoverIcon(if (ready) PointerIcon.Hand else PointerIcon.Default),
                contentAlignment = Alignment.Center,
            ) {
                Icon(Glyphs.ArrowUp, "Send", Modifier.size(19.dp), tint = if (ready) Ink.OnAccent else Ink.Faint)
            }
        }
    }
}
