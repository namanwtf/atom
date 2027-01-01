package atom.desktop

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import java.text.SimpleDateFormat
import java.util.Date

/** A place's scrolling body, at a comfortable reading width. */
@Composable
private fun PaneBody(content: @Composable ColumnScope.() -> Unit) {
    Box(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        Column(
            Modifier.widthIn(max = 820.dp).fillMaxWidth().padding(start = 32.dp, end = 32.dp, top = 8.dp, bottom = 32.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
            content = content,
        )
    }
}

@Composable
private fun SectionTitle(text: String) {
    Text(text, style = MaterialTheme.typography.titleMedium)
}

/** The phone: which phones are linked and connected, pairing another, and what the phone may use on this computer. */
@Composable
internal fun PhonePane(model: WindowModel, s: WindowModel.State) {
    Column(Modifier.fillMaxSize()) {
        PaneHeader("Phone", "Use your phone from this computer.") {
            if (s.pairingCode == null) {
                MainButton(if (s.phones.isEmpty()) "Link a phone" else "Link another phone", onClick = { model.startPairing() }, icon = Glyphs.Plus)
            }
        }
        PaneBody {
            if (s.pairingCode != null) {
                Panel(Modifier.fillMaxWidth(), padding = 24.dp) {
                    Text("Scan this code with your phone", style = MaterialTheme.typography.titleMedium)
                    Spacer(Modifier.height(4.dp))
                    PairingPanel(model, s, cancel = { model.cancelPairing() })
                }
            }
            Panel(Modifier.fillMaxWidth()) {
                SectionTitle("Linked phones")
                if (s.phones.isEmpty()) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        GlyphTile(Glyphs.Phone, tint = Ink.Muted)
                        Spacer(Modifier.width(14.dp))
                        Text("No phone linked yet. Link one to use it from here.", style = MaterialTheme.typography.bodyMedium, color = Ink.Muted)
                    }
                }
                s.phones.forEach { p ->
                    val on = p.name in s.connected
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        GlyphTile(Glyphs.Phone, tint = if (on) Ink.Green else Ink.Muted, fill = if (on) Ink.Green.copy(alpha = 0.12f) else androidx.compose.ui.graphics.Color(0x14FFFFFF))
                        Spacer(Modifier.width(14.dp))
                        Column(Modifier.weight(1f)) {
                            Text(p.name, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Dot(if (on) Ink.Green else Ink.Amber, 7.dp)
                                Spacer(Modifier.width(6.dp))
                                Text(
                                    (if (on) "Connected" else "Not connected") + " · linked " + day(p.pairedAt),
                                    style = MaterialTheme.typography.bodySmall, color = Ink.Muted,
                                )
                            }
                        }
                        LinkButton("Unlink", onClick = { model.forget(p.name) }, color = Ink.Red)
                    }
                }
                if (s.phones.isNotEmpty() && s.connected.isEmpty()) {
                    Row(Modifier.padding(top = 4.dp), verticalAlignment = Alignment.Top) {
                        Icon(Glyphs.Info, null, Modifier.padding(top = 2.dp).size(16.dp), tint = Ink.Muted)
                        Spacer(Modifier.width(8.dp))
                        Text(
                            "To connect, open ATOM on the phone, go to Settings › Linked devices and switch it on. Both need the same Wi-Fi.",
                            style = MaterialTheme.typography.bodyMedium, color = Ink.Muted,
                        )
                    }
                }
                if (s.pairingCode == null) {
                    s.pairingNote?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = Ink.Muted) }
                }
            }
            s.sharing?.let { sh ->
                Panel(Modifier.fillMaxWidth()) {
                    Column {
                        SectionTitle("What your phone may use here")
                        Text("When you ask on the phone, ATOM can reach this computer.", style = MaterialTheme.typography.bodySmall, color = Ink.Muted)
                    }
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        SwitchRow("Open links and files", "Show a page or a file on this screen.", sh.open) { model.setSharing(sh.copy(open = it)) }
                        SwitchRow("See files", "In Documents, Downloads and Desktop.", sh.files) { model.setSharing(sh.copy(files = it)) }
                        if (sh.files) SwitchRow("Save files there", "Make and change files in those folders.", sh.changeFiles) { model.setSharing(sh.copy(changeFiles = it)) }
                        SwitchRow("Run terminal commands", "The phone asks you every time.", sh.terminal) { model.setSharing(sh.copy(terminal = it)) }
                        SwitchRow("See and use this screen", "Look at the screen, click and type.", sh.screen) { model.setSharing(sh.copy(screen = it)) }
                    }
                }
            }
            Row(Modifier.padding(start = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(Glyphs.Computer, null, Modifier.size(16.dp), tint = Ink.Faint)
                Spacer(Modifier.width(8.dp))
                Text("This computer: ${model.computerName} · key ${model.shortKey}", style = MaterialTheme.typography.bodySmall, color = Ink.Faint)
            }
        }
    }
}

private fun day(ms: Long): String = runCatching { SimpleDateFormat("d MMM yyyy").format(Date(ms)) }.getOrDefault("")

/** The AI for chat: the one in use and the ways to change it. */
@Composable
internal fun AiPane(model: WindowModel, s: WindowModel.State, chooseAi: () -> Unit) {
    Column(Modifier.fillMaxSize()) {
        PaneHeader("AI", "What understands you and answers in the chat.")
        PaneBody {
            if (s.ai != null) {
                SectionTitle("In use")
                CurrentAi(s.ai, change = chooseAi)
                Spacer(Modifier.height(4.dp))
                SectionTitle("Other ways")
            } else {
                Panel(Modifier.fillMaxWidth(), color = androidx.compose.ui.graphics.Color(0xFF1F1A0E), edge = Ink.Amber.copy(alpha = 0.35f)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Glyphs.Spark, null, Modifier.size(20.dp), tint = Ink.Amber)
                        Spacer(Modifier.width(12.dp))
                        Text("No AI chosen yet. Pick one way below, then chat.", style = MaterialTheme.typography.bodyMedium)
                    }
                }
            }
            AiOptions(model, s, chooseAi)
            Box(Modifier.height(1.dp).fillMaxWidth().background(Ink.Edge))
            Row(verticalAlignment = Alignment.Top) {
                Icon(Glyphs.Shield, null, Modifier.padding(top = 2.dp).size(16.dp), tint = Ink.Faint)
                Spacer(Modifier.width(8.dp))
                Text(
                    "Keys stay on this computer. With offline AI, chats never leave it.",
                    style = MaterialTheme.typography.bodySmall, color = Ink.Faint,
                )
            }
        }
    }
}
