package atom.desktop

import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.unit.dp
import dev.chrisbanes.haze.hazeSource
import dev.chrisbanes.haze.rememberHazeState
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.MiuixScrollBehavior
import top.yukonga.miuix.kmp.basic.Scaffold
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TopAppBar
import top.yukonga.miuix.kmp.basic.verticalScrollBar
import top.yukonga.miuix.kmp.interfaces.ExperimentalScrollBarApi
import top.yukonga.miuix.kmp.preference.SwitchPreference
import top.yukonga.miuix.kmp.utils.overScrollVertical
import java.text.SimpleDateFormat
import java.util.Date

/** The widest a place's cards grow: wider lines are hard to read. */
private val ReadingWidth = 820.dp

/**
 * A place as on the phone's settings pages: a large title that shrinks into the bar as the page scrolls, over a
 * frosted bar the page scrolls under, and the page as a list of cards.
 */
@OptIn(ExperimentalScrollBarApi::class)
@Composable
internal fun LargeTitlePane(title: String, chrome: Chrome, actions: @Composable RowScope.() -> Unit = {}, content: LazyListScope.() -> Unit) {
    val behavior = MiuixScrollBehavior()
    val glass = rememberHazeState()
    val list = rememberLazyListState()
    Scaffold(
        containerColor = Color.Transparent,
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        topBar = {
            Column(Modifier.fillMaxWidth().frosted(glass)) {
                // Under the Mac's title bar strip, or a little room above the bar's buttons.
                Spacer(Modifier.height(if (chrome.top > 0.dp) chrome.top else 6.dp))
                TopAppBar(
                    title = title,
                    color = Color.Transparent,
                    scrollBehavior = behavior,
                    actions = actions,
                    defaultWindowInsetsPadding = false,
                    titlePadding = 28.dp,
                    actionIconPadding = 20.dp,
                )
            }
        },
    ) { padding ->
        LazyColumn(
            Modifier.fillMaxSize()
                .verticalScrollBar(list, topAppBarScrollBehavior = behavior)
                .hazeSource(glass)
                .overScrollVertical(onOffsetChanged = { behavior.state.overscrollOffset = it })
                .nestedScroll(behavior.nestedScrollConnection),
            state = list,
            contentPadding = PaddingValues(start = 24.dp, end = 24.dp, top = padding.calculateTopPadding(), bottom = 32.dp),
            overscrollEffect = null,
            content = content,
        )
    }
}

/** One block of a place, no wider than [ReadingWidth]. */
internal fun LazyListScope.block(content: @Composable () -> Unit) {
    item { Box(Modifier.widthIn(max = ReadingWidth).fillMaxWidth()) { content() } }
}

/** The line under a place's title, saying what it is for. */
@Composable
internal fun Lead(text: String) {
    Text(text, style = Type.Body, color = Ink.Muted, modifier = Modifier.padding(start = 4.dp, bottom = 4.dp))
}

/** A quiet note under a card: a glyph and a line or two of small text. */
@Composable
internal fun Footnote(icon: androidx.compose.ui.graphics.vector.ImageVector, text: String, modifier: Modifier = Modifier) {
    Row(modifier.padding(horizontal = 16.dp), verticalAlignment = Alignment.Top) {
        Icon(icon, null, Modifier.padding(top = 1.dp).size(15.dp), tint = Ink.Faint)
        Spacer(Modifier.width(8.dp))
        Text(text, style = Type.Small, color = Ink.Muted)
    }
}

/** The phone: which phones are linked and connected, pairing another, and what the phone may use on this computer. */
@Composable
internal fun PhonePane(model: WindowModel, s: WindowModel.State, chrome: Chrome) {
    LargeTitlePane(
        "Phone",
        chrome,
        actions = {
            if (s.pairingCode == null) {
                MainButton(if (s.phones.isEmpty()) "Link a phone" else "Link another phone", onClick = { model.startPairing() }, icon = Glyphs.Plus)
            }
        },
    ) {
        block { Lead("Use your phone from this computer.") }
        if (s.pairingCode != null) {
            block { Section("Scan this code with your phone") }
            block { Group(padding = 20.dp) { PairingPanel(model, s, cancel = { model.cancelPairing() }) } }
        }
        block { Section("Linked phones") }
        block {
            Group {
                if (s.phones.isEmpty()) {
                    BasicComponent(
                        title = "No phone linked yet",
                        summary = "Link one to use it from here.",
                        startAction = { Box(Modifier.padding(end = 14.dp)) { GlyphTile(Glyphs.Phone, tint = Ink.Muted, fill = Ink.Raised) } },
                    )
                }
                s.phones.forEach { p ->
                    val on = p.name in s.connected
                    BasicComponent(
                        title = p.name,
                        summary = (if (on) "Connected" else "Not connected") + " · linked " + day(p.pairedAt),
                        startAction = {
                            Box(Modifier.padding(end = 14.dp)) {
                                Box {
                                    GlyphTile(Glyphs.Phone, tint = if (on) Ink.Green else Ink.Muted, fill = if (on) Ink.GreenSoft else Ink.Raised)
                                    Dot(if (on) Ink.Green else Ink.Amber, 10.dp, Modifier.align(Alignment.BottomEnd).border(2.dp, Ink.Card, CircleShape))
                                }
                            }
                        },
                        endActions = { LinkButton("Unlink", onClick = { model.forget(p.name) }, color = Ink.Red) },
                    )
                }
            }
        }
        if (s.phones.isNotEmpty() && s.connected.isEmpty()) {
            block {
                Footnote(
                    Glyphs.Info,
                    "To connect, open ATOM on the phone, go to Settings › Linked devices and switch it on. Both need the same Wi-Fi.",
                    Modifier.padding(top = 10.dp),
                )
            }
        }
        if (s.pairingCode == null) {
            s.pairingNote?.let { note -> block { Footnote(Glyphs.Info, note, Modifier.padding(top = 10.dp)) } }
        }
        s.sharing?.let { sh ->
            block { Section("What your phone may use here") }
            block {
                Group {
                    SwitchPreference(sh.open, { model.setSharing(sh.copy(open = it)) }, "Open links and files", summary = "Show a page or a file on this screen.")
                    SwitchPreference(sh.files, { model.setSharing(sh.copy(files = it)) }, "See files", summary = "In Documents, Downloads and Desktop.")
                    if (sh.files) {
                        SwitchPreference(sh.changeFiles, { model.setSharing(sh.copy(changeFiles = it)) }, "Save files there", summary = "Make and change files in those folders.")
                    }
                    SwitchPreference(sh.terminal, { model.setSharing(sh.copy(terminal = it)) }, "Run terminal commands", summary = "The phone asks you every time.")
                    SwitchPreference(sh.screen, { model.setSharing(sh.copy(screen = it)) }, "See and use this screen", summary = "Look at the screen, click and type.")
                }
            }
            block { Footnote(Glyphs.Info, "When you ask on the phone, ATOM can reach this computer.", Modifier.padding(top = 10.dp)) }
        }
        block {
            Footnote(Glyphs.Computer, "This computer: ${model.computerName} · key ${model.shortKey}", Modifier.padding(top = 24.dp))
        }
    }
}

internal fun day(ms: Long): String = runCatching { SimpleDateFormat("d MMM yyyy").format(Date(ms)) }.getOrDefault("")

/** The AI for chat: the one in use and the ways to change it. */
@Composable
internal fun AiPane(model: WindowModel, s: WindowModel.State, chrome: Chrome, chooseAi: () -> Unit, chooseOffline: () -> Unit) {
    LargeTitlePane("AI", chrome) {
        block { Lead("What understands you and answers in the chat.") }
        if (s.ai != null) {
            block { Section("In use") }
            block { CurrentAi(s.ai, change = chooseAi) }
            block { Section("Other ways") }
        } else {
            block {
                WarnCard(Modifier.padding(top = 12.dp, bottom = 12.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        GlyphTile(Glyphs.Spark, tint = Ink.AmberText, fill = Ink.Amber.copy(alpha = 0.18f), size = 34.dp)
                        Spacer(Modifier.width(12.dp))
                        Text("No AI chosen yet. Pick one way below, then chat.", style = Type.Body, color = Ink.Text)
                    }
                }
            }
        }
        block { AiOptions(model, s, chooseAi, chooseOffline) }
        block { Footnote(Glyphs.Shield, "Keys stay on this computer. With offline AI, chats never leave it.", Modifier.padding(top = 16.dp)) }
    }
}
