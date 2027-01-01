package atom.desktop

import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.InfiniteProgressIndicator
import top.yukonga.miuix.kmp.basic.Text

/**
 * The first-run steps: link the phone (its QR code, what to do on the phone, and what may keep it from reaching this
 * computer), then choose an AI. Either step can be skipped; [done] leaves for the chat.
 */
@Composable
internal fun Setup(
    model: WindowModel,
    s: WindowModel.State,
    autoPair: Boolean,
    chrome: Chrome,
    chooseAi: () -> Unit,
    chooseOffline: () -> Unit,
    done: () -> Unit,
) {
    var step by remember { mutableStateOf(if (s.phones.isEmpty()) 1 else 2) }
    LaunchedEffect(s.phones.size) { if (s.phones.isNotEmpty() && step == 1) step = 2 }
    LaunchedEffect(step) { if (step == 1 && autoPair && s.pairingCode == null) model.startPairing() }
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().hairline().padding(top = chrome.top).padding(horizontal = 24.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Coin(30.dp)
            Spacer(Modifier.width(10.dp))
            Text("ATOM", style = Type.Title, color = Ink.Text)
            Spacer(Modifier.weight(1f))
            StepDot(1, "Link your phone", step == 1, s.phones.isNotEmpty())
            Box(Modifier.padding(horizontal = 12.dp).width(32.dp).height(1.dp).background(Ink.Faint))
            StepDot(2, "Choose an AI", step == 2, s.ai != null)
            Spacer(Modifier.weight(1f))
            LinkButton("Skip setup", onClick = { model.cancelPairing(); done() })
        }
        BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
          val visible = maxHeight
          ScrollArea(Modifier.fillMaxSize()) {
           Box(Modifier.fillMaxWidth().heightIn(min = visible), contentAlignment = Alignment.Center) {
            Column(Modifier.widthIn(max = 880.dp).fillMaxWidth().padding(horizontal = 32.dp, vertical = 28.dp)) {
                if (step == 1) {
                    Text("Link your phone", style = Type.Display, color = Ink.Text)
                    Spacer(Modifier.height(6.dp))
                    Text("Then ATOM can use your phone for you, right from this computer.", style = Type.Body, color = Ink.Muted)
                    Spacer(Modifier.height(24.dp))
                    Group(padding = 24.dp) { PairingPanel(model, s) }
                    Spacer(Modifier.height(24.dp))
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                        SoftButton("Skip for now", onClick = { model.cancelPairing(); step = 2 })
                    }
                } else {
                    if (s.phones.isNotEmpty()) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            GlyphTile(Glyphs.Check, tint = Ink.Green, fill = Ink.GreenSoft, size = 24.dp)
                            Spacer(Modifier.width(8.dp))
                            Text("${s.phones.last().name} is linked", style = Type.Label, color = Ink.Green)
                        }
                        Spacer(Modifier.height(14.dp))
                    }
                    Text(if (s.ai == null) "Choose an AI" else "You're all set", style = Type.Display, color = Ink.Text)
                    Spacer(Modifier.height(6.dp))
                    Text(
                        if (s.ai == null) "The AI is what understands you and answers. Pick one way to get it." else "Ask ATOM anything in the chat.",
                        style = Type.Body, color = Ink.Muted,
                    )
                    Spacer(Modifier.height(24.dp))
                    if (s.ai != null) {
                        CurrentAi(s.ai, change = chooseAi)
                        Spacer(Modifier.height(24.dp))
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                            MainButton("Start chatting", onClick = done, icon = Glyphs.Chat)
                        }
                    } else {
                        AiOptions(model, s, chooseAi, chooseOffline)
                        Spacer(Modifier.height(24.dp))
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            if (s.phones.isEmpty()) LinkButton("Back", onClick = { step = 1 })
                            Spacer(Modifier.weight(1f))
                            SoftButton("Skip for now", onClick = done)
                        }
                    }
                }
            }
           }
          }
        }
    }
}

@Composable
private fun StepDot(n: Int, label: String, current: Boolean, finished: Boolean) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(
            Modifier.size(24.dp).clip(CircleShape).background(
                when {
                    finished -> Ink.Green
                    current -> Ink.Accent
                    else -> Ink.Raised
                },
            ),
            contentAlignment = Alignment.Center,
        ) {
            if (finished) Icon(Glyphs.Check, null, Modifier.size(14.dp), tint = Color.White)
            else Text("$n", style = Type.Small, fontWeight = FontWeight.Bold, color = if (current) Ink.OnAccent else Ink.Muted)
        }
        Spacer(Modifier.width(8.dp))
        Text(label, style = Type.Label, color = if (current) Ink.Text else Ink.Muted)
    }
}

/**
 * The pairing code with what to do on the phone, and under it what may keep the phone out. Side by side when there is
 * room, one under the other when not.
 */
@Composable
internal fun PairingPanel(model: WindowModel, s: WindowModel.State, cancel: (() -> Unit)? = null) {
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        when {
            maxWidth >= 640.dp -> Row(horizontalArrangement = Arrangement.spacedBy(28.dp)) {
                Column(Modifier.width(264.dp)) { CodeCard(model, s, cancel, 264.dp) }
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(20.dp)) {
                    PhoneSteps()
                    NetworkHelp(model, s)
                }
            }
            maxWidth >= 420.dp -> Column(verticalArrangement = Arrangement.spacedBy(20.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(20.dp)) {
                    Column(Modifier.width(216.dp)) { CodeCard(model, s, cancel, 216.dp) }
                    Column(Modifier.weight(1f)) { PhoneSteps() }
                }
                NetworkHelp(model, s)
            }
            else -> Column(verticalArrangement = Arrangement.spacedBy(20.dp)) {
                Column(Modifier.width(240.dp)) { CodeCard(model, s, cancel, 240.dp) }
                NetworkHelp(model, s)
                PhoneSteps()
            }
        }
    }
}

/** The QR code on a white card with a live "waiting" line and the time it has left; or a button to make one. */
@Composable
private fun CodeCard(model: WindowModel, s: WindowModel.State, cancel: (() -> Unit)?, side: androidx.compose.ui.unit.Dp) {
    val code = s.pairingCode
    Box(
        Modifier.size(side).clip(RoundedCornerShape(22.dp)).background(if (code != null) Color.White else Ink.Raised)
            .border(1.dp, if (code != null) Color(0x14000000) else Ink.Edge, RoundedCornerShape(22.dp)),
        contentAlignment = Alignment.Center,
    ) {
        if (code != null) {
            Qr(code, Modifier.size(side - 44.dp))
        } else {
            Column(Modifier.padding(20.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(14.dp)) {
                if (side >= 240.dp) GlyphTile(Glyphs.Phone, size = 48.dp)
                Text(
                    s.pairingNote ?: "Show a code, then scan it with your phone.",
                    style = Type.Summary, color = Ink.Muted, textAlign = TextAlign.Center,
                )
                MainButton("Show the code", onClick = { model.startPairing() })
            }
        }
    }
    if (code != null) {
        Spacer(Modifier.height(16.dp))
        val started = remember(code) { System.currentTimeMillis() }
        var now by remember { mutableLongStateOf(started) }
        LaunchedEffect(code) {
            while (true) {
                delay(1_000)
                now = System.currentTimeMillis()
            }
        }
        val left = ((WindowModel.PAIRING_MS - (now - started)) / 1000).coerceAtLeast(0)
        Row(verticalAlignment = Alignment.CenterVertically) {
            Pulse(Ink.Amber)
            Spacer(Modifier.width(10.dp))
            Text("Waiting for your phone…", style = Type.RowStrong, color = Ink.Text)
        }
        Spacer(Modifier.height(4.dp))
        Text(
            "The code works for %d:%02d more.".format(left / 60, left % 60),
            style = Type.Small, color = Ink.Muted, modifier = Modifier.padding(start = 26.dp),
        )
        Spacer(Modifier.height(8.dp))
        Row(Modifier.padding(start = 14.dp)) {
            LinkButton("New code", onClick = { model.startPairing() }, modifier = Modifier.padding(end = 4.dp))
            if (cancel != null) LinkButton("Cancel", onClick = cancel)
        }
    }
}

/** A softly pulsing dot: something is waiting. */
@Composable
internal fun Pulse(color: Color) {
    val t = rememberInfiniteTransition()
    val a by t.animateFloat(0.35f, 1f, infiniteRepeatable(tween(900), RepeatMode.Reverse))
    Box(contentAlignment = Alignment.Center) {
        Box(Modifier.size(16.dp).alpha(a * 0.35f).clip(CircleShape).background(color))
        Dot(color, 8.dp)
    }
}

/** What to do on the phone, in three short numbered steps. */
@Composable
private fun PhoneSteps() {
    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Text("On your phone", style = Type.Title, color = Ink.Text)
        Numbered(1, "Use the **same Wi-Fi** as this computer.")
        Numbered(2, "Open ATOM and go to **Settings › Linked devices**.")
        Numbered(3, "Tap **Pair a computer** and point the camera at this code.")
    }
}

@Composable
private fun Numbered(n: Int, text: String) {
    Row(verticalAlignment = Alignment.Top) {
        Box(Modifier.size(24.dp).clip(CircleShape).background(Ink.AccentSoft), contentAlignment = Alignment.Center) {
            Text("$n", style = Type.Small, fontWeight = FontWeight.Bold, color = Ink.Accent)
        }
        Spacer(Modifier.width(12.dp))
        Text(bolded(text), style = Type.Body, color = Ink.Muted, modifier = Modifier.padding(top = 1.dp))
    }
}

/**
 * What may keep the phone from reaching this computer (firewall, VPN, no network), with a one-click fix where there
 * is one; a calm "looks good" line otherwise.
 */
@Composable
internal fun NetworkHelp(model: WindowModel, s: WindowModel.State) {
    val check = s.netCheck
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        when {
            check == null && s.pairingCode != null -> Row(verticalAlignment = Alignment.CenterVertically) {
                InfiniteProgressIndicator(color = Ink.Muted, size = 16.dp)
                Spacer(Modifier.width(10.dp))
                Text("Checking this computer's network…", style = Type.Summary, color = Ink.Muted)
            }
            check == null -> Unit
            check.ok -> Row(verticalAlignment = Alignment.CenterVertically) {
                GlyphTile(Glyphs.Wifi, tint = Ink.Green, fill = Ink.GreenSoft, size = 34.dp)
                Spacer(Modifier.width(12.dp))
                Column {
                    Text("This computer's network looks good", style = Type.RowStrong, color = Ink.Text)
                    check.addresses.firstOrNull()?.let {
                        // The address itself in the code font, so its digits line up and read clearly.
                        val line = buildAnnotatedString {
                            append("Its address: ")
                            withStyle(SpanStyle(fontFamily = BrandFonts.Mono)) { append(it) }
                        }
                        Text(line, style = Type.Small, color = Ink.Muted)
                    }
                }
            }
            else -> {
                check.problems.forEach { p -> ProblemCard(model, s, p) }
                // The phone is not left stuck: when it cannot get in, this computer dials it (DialBack).
                if (s.pairingCode != null) {
                    Row(verticalAlignment = Alignment.Top) {
                        Icon(Glyphs.Info, null, Modifier.padding(top = 2.dp).size(16.dp), tint = Ink.Muted)
                        Spacer(Modifier.width(8.dp))
                        Text("If your phone still cannot get in, this computer tries to reach the phone instead.", style = Type.Summary, color = Ink.Muted)
                    }
                }
            }
        }
        s.pairingNote?.takeIf { s.pairingCode != null }?.let { note ->
            Row(verticalAlignment = Alignment.Top) {
                Icon(Glyphs.Info, null, Modifier.padding(top = 2.dp).size(16.dp), tint = Ink.Muted)
                Spacer(Modifier.width(8.dp))
                Text(note, style = Type.Summary, color = Ink.Muted)
            }
        }
        if (check != null && !check.ok) {
            LinkButton("Check again", onClick = { model.checkNetwork() }, enabled = !s.fixing)
        }
    }
}

@Composable
private fun ProblemCard(model: WindowModel, s: WindowModel.State, p: NetCheck.Problem) {
    WarnCard {
        Row(verticalAlignment = Alignment.Top) {
            GlyphTile(Glyphs.Warning, tint = Ink.AmberText, fill = Ink.Amber.copy(alpha = 0.18f), size = 34.dp)
            Spacer(Modifier.width(12.dp))
            Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(p.title, style = Type.RowStrong, color = Ink.Text)
                Text(p.detail, style = Type.Summary, color = Ink.Muted)
            }
        }
        val fix = p.fix
        if (fix != null) {
            Column(Modifier.padding(start = 46.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                MainButton(
                    if (s.fixing) "Waiting for your password…" else "Let ATOM through the firewall",
                    onClick = { model.fixNetwork(fix) },
                    enabled = !s.fixing,
                    icon = Glyphs.Shield,
                )
                Text("Your computer asks for its password once.", style = Type.Small, color = Ink.Muted)
            }
        }
    }
}

/**
 * The ways to get an AI: the same as the phone's (one tap here, one on the phone), with a key, or offline on this
 * computer.
 */
@Composable
internal fun AiOptions(model: WindowModel, s: WindowModel.State, chooseAi: () -> Unit, chooseOffline: () -> Unit) {
    val phone: @Composable (Modifier) -> Unit = { m ->
        val on = s.connected.isNotEmpty()
        Option(
            m, Glyphs.Phone, "Same as my phone",
            when {
                s.phones.isEmpty() -> "Link your phone first. Then use the AI you already set up there, keys and all."
                on -> "Use the AI and keys your phone already has. You say yes on the phone."
                else -> "On your phone: **Settings › Linked devices › Copy my AI setup**. It shows up here by itself."
            },
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (on) {
                    MainButton("Use my phone's AI", onClick = { model.askPhoneAi() }, enabled = s.aiAsk == null || !s.aiAsk.endsWith("…"))
                } else if (s.phones.isNotEmpty()) {
                    Row(Modifier.padding(vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                        Dot(Ink.Amber, 7.dp)
                        Spacer(Modifier.width(8.dp))
                        Text("Your phone is not connected", style = Type.Small, color = Ink.Muted)
                    }
                }
                s.aiAsk?.let { Text(it, style = Type.Small, color = Ink.Muted) }
            }
        }
    }
    val key: @Composable (Modifier) -> Unit = { m ->
        Option(m, Glyphs.Key, "With your own key", "OpenAI, Gemini, OpenRouter and more. Paste the key from your account.") {
            if (s.connected.isEmpty()) MainButton("Enter a key", onClick = chooseAi) else SoftButton("Enter a key", onClick = chooseAi)
        }
    }
    val offline: @Composable (Modifier) -> Unit = { m ->
        val pick = LocalAi.recommended(s.local.memoryGb)
        Option(m, Glyphs.Chip, "Offline", "Free and private: runs on this computer. A download of about ${pick.gb} GB the first time.") {
            if (s.offline != null) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    InfiniteProgressIndicator(color = Ink.Muted, size = 16.dp)
                    Spacer(Modifier.width(10.dp))
                    Text(s.offline, style = Type.Small, color = Ink.Muted, modifier = Modifier.weight(1f))
                    LinkButton("Show", onClick = chooseOffline)
                }
            } else {
                SoftButton("Choose a model", onClick = chooseOffline)
            }
        }
    }
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        if (maxWidth >= 700.dp) {
            Row(Modifier.fillMaxWidth().height(IntrinsicSize.Max), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                phone(Modifier.weight(1f).fillMaxHeight())
                key(Modifier.weight(1f).fillMaxHeight())
                offline(Modifier.weight(1f).fillMaxHeight())
            }
        } else {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                phone(Modifier.fillMaxWidth())
                key(Modifier.fillMaxWidth())
                offline(Modifier.fillMaxWidth())
            }
        }
    }
}

@Composable
private fun Option(
    modifier: Modifier,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    title: String,
    detail: String,
    action: @Composable () -> Unit,
) {
    Group(modifier, padding = 18.dp) {
        GlyphTile(icon)
        Spacer(Modifier.height(12.dp))
        Text(title, style = Type.RowStrong, color = Ink.Text)
        Spacer(Modifier.height(4.dp))
        Text(bolded(detail), style = Type.Summary, color = Ink.Muted)
        Spacer(Modifier.heightIn(min = 14.dp).weight(1f))
        action()
    }
}

/** The AI in use, with a button to change it. */
@Composable
internal fun CurrentAi(ai: DesktopAi, change: () -> Unit) {
    Group {
        Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
            GlyphTile(Glyphs.Spark, tint = Ink.Green, fill = Ink.GreenSoft, size = 42.dp)
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Text(ai.label, style = Type.RowStrong, color = Ink.Text)
                Text(
                    listOfNotNull(ai.model.ifBlank { null }, ai.fromPhone?.let { "from $it" }).joinToString(" · ").ifBlank { "Its usual model" },
                    style = Type.Summary, color = Ink.Muted,
                )
            }
            SoftButton("Change", onClick = change)
        }
    }
}
