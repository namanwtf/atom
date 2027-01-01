package atom.overlay.run

import android.os.Build
import android.view.RoundedCorner
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import atom.core.agent.TaskStatus
import atom.overlay.Overlay
import atom.overlay.R
import atom.overlay.ui.ApprovalCard
import atom.overlay.ui.EdgeGlowStyle
import atom.overlay.ui.drawEdgeGlow
import atom.overlay.ui.rememberDisplayCorner
import atom.overlay.ui.OverlayIcons
import atom.overlay.ui.PillButton
import atom.ui.feature.RunPhase
import atom.ui.feature.RunSource
import atom.ui.theme.AtomIcons
import kotlinx.coroutines.delay

private val Emphasized = CubicBezierEasing(0.2f, 0f, 0f, 1f)
private val Amber = Color(0xFFFF9F0A)
private val Green = Color(0xFF34C759)

/** The status capsule at the top centre while a run uses the screen; tap it for the controls. */
@Composable
internal fun RunCapsule() {
    val view = RunOverlays.view ?: return
    val locked = RunOverlays.locked
    if (RunOverlays.expanded && !RunOverlays.steering) {
        LaunchedEffect(view.conversationId, RunOverlays.expanded) {
            delay(AUTO_COLLAPSE_MS)
            if (!RunOverlays.steering && RunOverlays.view?.pending == null) RunOverlays.expanded = false
        }
    }
    val enter = remember { Animatable(0f) }
    LaunchedEffect(Unit) { enter.animateTo(1f, tween(260, easing = Emphasized)) }
    // Over the lock screen a pending approval does not open the controls: they would only say "Unlock to answer".
    val expanded = RunOverlays.expanded || (view.pending != null && !locked)
    val stage = expanded && view.viewfinder && !locked
    // Open, the controls take the screen's width (up to a tablet-friendly limit) so approvals and buttons are easy
    // to read and hit; closed, a pill wide enough for the status and its two buttons.
    val screenWidth = LocalConfiguration.current.screenWidthDp.dp
    val open = (screenWidth - 24.dp).coerceIn(280.dp, 440.dp)
    val width by animateDpAsState(
        when {
            expanded -> open
            else -> 340.dp.coerceAtMost(open)
        },
        tween(260, easing = Emphasized),
        label = "width",
    )
    val corner = if (expanded) 28.dp else 26.dp
    val accent = phaseAccent(view)
    val shape = RoundedCornerShape(corner)
    val capsuleDescription = stringResource(R.string.overlay_capsule_cd, phaseLabel(view))
    Box(Modifier.padding(horizontal = 12.dp, vertical = 6.dp)) {
        Column(
            Modifier
                .width(width)
                .graphicsLayer {
                    translationY = (1f - enter.value) * -48.dp.toPx()
                    alpha = (enter.value * 1.45f).coerceAtMost(1f)
                }
                .shadow(14.dp, shape, ambientColor = accent, spotColor = accent)
                .clip(shape)
                // Solid, so the status and buttons read clearly over any app.
                .background(MaterialTheme.colorScheme.surfaceContainer)
                .border(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f), shape)
                .clickable(enabled = !expanded && !locked) { RunOverlays.expanded = true }
                .semantics { if (!expanded) contentDescription = capsuleDescription },
        ) {
            CollapsedRow(view, accent, expanded, locked)
            AnimatedVisibility(
                expanded || locked,
                enter = expandVertically(tween(260, easing = Emphasized)) + fadeIn(tween(260, easing = Emphasized)),
                exit = shrinkVertically(tween(200, easing = Emphasized)) + fadeOut(tween(160)),
            ) {
                if (locked) LockedControls(view) else Controls(view, stage)
            }
        }
    }
}

private const val AUTO_COLLAPSE_MS = 15_000L

@Composable
private fun phaseAccent(v: CapsuleView): Color = when {
    v.phase == RunPhase.Paused -> Amber
    else -> MaterialTheme.colorScheme.primary
}

@Composable
private fun phaseLabel(v: CapsuleView): String = stringResource(
    // Only the run holding phone control runs screen tools, so a waiting run is the one this capsule shows.
    when (RunOverlays.statusOf(v, atom.ui.feature.ScreenWait.tasks.collectAsState().value.isNotEmpty())) {
        CapsuleStatus.Starting -> R.string.overlay_phase_starting
        CapsuleStatus.Reasoning -> R.string.overlay_phase_reasoning
        CapsuleStatus.Working -> R.string.overlay_phase_working
        CapsuleStatus.GeneratingAnswer -> R.string.overlay_phase_answering
        CapsuleStatus.Stopping -> R.string.overlay_phase_stopping
        CapsuleStatus.Paused -> R.string.overlay_phase_paused
        CapsuleStatus.WaitingForControl -> R.string.overlay_phase_waiting_control
        CapsuleStatus.WaitingForUnlock -> R.string.overlay_phase_waiting_unlock
        CapsuleStatus.NeedsApproval -> R.string.overlay_phase_approval
        CapsuleStatus.Continuing -> R.string.overlay_phase_continuing
        CapsuleStatus.InputReceived -> R.string.overlay_input_received
        CapsuleStatus.FinishingUp -> R.string.overlay_finishing_up
        CapsuleStatus.InputUnsupported -> R.string.overlay_input_unsupported
    },
)

@Composable
private fun CollapsedRow(v: CapsuleView, accent: Color, expanded: Boolean, locked: Boolean) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 60.dp).padding(start = 16.dp, end = 8.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        PhaseIndicator(
            when {
                v.phase == RunPhase.Paused -> Phase.Paused
                v.pending != null -> Phase.Waiting
                else -> Phase.Running
            },
            accent,
        )
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            AnimatedContent(
                targetState = phaseLabel(v),
                transitionSpec = {
                    (slideInVertically(tween(220)) { it / 2 } + fadeIn(tween(220))) togetherWith
                        (slideOutVertically(tween(180)) { -it / 2 } + fadeOut(tween(180)))
                },
                label = "status",
            ) { label ->
                Text(label, color = MaterialTheme.colorScheme.onSurface, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            // The step names what Atom is doing (an app, a contact, typed text): not shown over the lock screen.
            val thought = when {
                v.phase == RunPhase.Paused -> stringResource(R.string.overlay_paused_detail)
                locked -> null
                else -> v.step
            }
            AnimatedContent(targetState = thought, transitionSpec = { fadeIn(tween(220)) togetherWith fadeOut(tween(220)) }, label = "thought") { t ->
                if (t != null) {
                    Text(
                        t,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        fontSize = 13.sp,
                        lineHeight = 17.sp,
                        maxLines = 1,
                        overflow = TextOverflow.StartEllipsis,
                    )
                }
            }
        }
        if (v.viewfinder && !expanded && !locked) {
            val run = RunOverlays.runFor(v.conversationId)
            val slot = Overlay.viewfinder
            if (run != null && slot != null) {
                Spacer(Modifier.width(10.dp))
                slot.Viewfinder(run, Modifier.size(width = 22.dp, height = 40.dp).clip(RoundedCornerShape(5.dp)))
            }
        }
        // Closed, the two things most often needed are one tap away: talk to the job, and stop it.
        if (!expanded && !locked) {
            Spacer(Modifier.width(6.dp))
            if (talkAvailable()) RoundAction(AtomIcons.Mic, stringResource(R.string.overlay_talk), MaterialTheme.colorScheme.primary) { RunOverlays.talk() }
            RoundAction(AtomIcons.Stop, stringResource(R.string.overlay_stop), MaterialTheme.colorScheme.error, RunOverlays::stop)
        }
    }
}

/** True while "Hey ATOM" runs, so its microphone can take words for the job. */
@Composable
private fun talkAvailable(): Boolean {
    val state by atom.voice.Wake.state.collectAsState()
    return state is atom.voice.WakeState.Listening || state is atom.voice.WakeState.Paused
}

/** A 44dp round button in the closed pill. */
@Composable
private fun RoundAction(icon: ImageVector, label: String, tint: Color, onClick: () -> Unit) {
    Box(
        Modifier
            .padding(start = 4.dp)
            .size(44.dp)
            .clip(CircleShape)
            .background(MaterialTheme.colorScheme.surfaceContainerHigh)
            .clickable(onClick = onClick)
            .semantics { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, null, Modifier.size(20.dp), tint = tint)
    }
}

private enum class Phase { Running, Paused, Waiting, Finished, Failed }

/** 14dp: a spinning sweep arc round a breathing dot while running; a ring when paused; a dot when finished. */
@Composable
private fun PhaseIndicator(phase: Phase, accent: Color) {
    val error = MaterialTheme.colorScheme.error
    when (phase) {
        Phase.Running -> {
            val t = rememberInfiniteTransition(label = "phase")
            val turn by t.animateFloat(0f, 360f, infiniteRepeatable(tween(1100, easing = LinearEasing)), label = "turn")
            val dot by t.animateFloat(0.55f, 1f, infiniteRepeatable(tween(900), RepeatMode.Reverse), label = "dot")
            Canvas(Modifier.size(14.dp)) {
                drawCircle(accent.copy(alpha = 0.18f))
                val stroke = 1.8.dp.toPx()
                rotate(turn) {
                    drawArc(
                        Brush.sweepGradient(listOf(accent.copy(alpha = 0f), accent), center = center),
                        0f,
                        300f,
                        false,
                        Offset(stroke / 2f, stroke / 2f),
                        Size(size.width - stroke, size.height - stroke),
                        style = Stroke(stroke, cap = StrokeCap.Round),
                    )
                }
                drawCircle(accent, radius = size.minDimension * 0.16f * dot)
            }
        }
        Phase.Paused, Phase.Waiting -> Canvas(Modifier.size(14.dp)) {
            val stroke = 2.dp.toPx()
            drawCircle(accent, radius = size.minDimension / 2f - stroke / 2f, style = Stroke(stroke))
            if (phase == Phase.Waiting) drawCircle(accent, radius = size.minDimension * 0.14f)
        }
        Phase.Finished -> Canvas(Modifier.size(14.dp)) { drawCircle(Green, radius = size.minDimension * 0.36f) }
        Phase.Failed -> Canvas(Modifier.size(14.dp)) { drawCircle(error, radius = size.minDimension * 0.36f) }
    }
}

@Composable
private fun Controls(v: CapsuleView, stage: Boolean) {
    Column(Modifier.fillMaxWidth().padding(start = 14.dp, end = 14.dp, bottom = 14.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (stage) {
            val run = RunOverlays.runFor(v.conversationId)
            val slot = Overlay.viewfinder
            if (run != null && slot != null) slot.Viewfinder(run, Modifier.fillMaxWidth().height(180.dp).clip(RoundedCornerShape(16.dp)))
        }
        v.pending?.let { approval -> ApprovalCard(approval, onAnswer = RunOverlays::answer) }
        if (RunOverlays.steering) {
            SteerField()
        } else {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                val c = MaterialTheme.colorScheme
                val wide = Modifier.weight(1f)
                ControlButton(OverlayIcons.Steer, stringResource(R.string.overlay_reply), c.onSurface, wide, RunOverlays::beginSteer)
                if (talkAvailable()) ControlButton(AtomIcons.Mic, stringResource(R.string.overlay_talk), c.primary, wide) { RunOverlays.talk() }
                if (v.phase == RunPhase.Paused) {
                    ControlButton(Icons.Filled.PlayArrow, stringResource(R.string.overlay_resume), c.primary, wide) { RunOverlays.resume() }
                } else {
                    ControlButton(OverlayIcons.Pause, stringResource(R.string.overlay_pause), c.onSurface, wide) { RunOverlays.pause() }
                }
                ControlButton(AtomIcons.Stop, stringResource(R.string.overlay_stop), c.error, wide, RunOverlays::stop)
            }
        }
    }
}

/** While the phone is locked: Stop, and "Unlock to answer" when an approval waits. Nothing else can be answered. */
@Composable
private fun LockedControls(v: CapsuleView) {
    val c = MaterialTheme.colorScheme
    Row(
        Modifier.fillMaxWidth().padding(start = 13.dp, end = 13.dp, bottom = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        if (v.pending != null) {
            Text(
                stringResource(R.string.overlay_unlock_to_answer),
                color = c.onSurfaceVariant,
                fontSize = 12.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
        } else {
            Spacer(Modifier.weight(1f))
        }
        ControlButton(AtomIcons.Stop, stringResource(R.string.overlay_stop), c.error, Modifier, RunOverlays::stop)
    }
}

/** A labelled control: icon over its name, 64dp tall, so it is easy to hit and to tell apart. */
@Composable
private fun ControlButton(icon: ImageVector, label: String, tint: Color, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Column(
        modifier
            .heightIn(min = 64.dp)
            .clip(RoundedCornerShape(18.dp))
            .background(MaterialTheme.colorScheme.surfaceContainerHigh)
            .clickable(onClick = onClick)
            .semantics { contentDescription = label }
            .padding(horizontal = 10.dp, vertical = 10.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Icon(icon, null, Modifier.size(22.dp), tint = tint)
        Spacer(Modifier.height(4.dp))
        Text(label, color = MaterialTheme.colorScheme.onSurface, fontSize = 12.sp, fontWeight = FontWeight.Medium, maxLines = 1)
    }
}

@Composable
private fun SteerField() {
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) {
        delay(50)
        runCatching { focus.requestFocus() }
    }
    val c = MaterialTheme.colorScheme
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Box(
            Modifier
                .fillMaxWidth()
                .heightIn(min = 52.dp, max = 132.dp)
                .clip(RoundedCornerShape(14.dp))
                .background(c.surfaceContainerHigh)
                .padding(horizontal = 12.dp, vertical = 12.dp),
        ) {
            if (RunOverlays.steerText.isEmpty()) {
                Text(stringResource(R.string.overlay_steer_hint), fontSize = 16.sp, color = c.onSurfaceVariant)
            }
            BasicTextField(
                value = RunOverlays.steerText,
                onValueChange = { RunOverlays.steerText = it },
                textStyle = TextStyle(fontFamily = atom.ui.theme.BrandFonts.Inter, color = c.onSurface, fontSize = 16.sp),
                cursorBrush = SolidColor(c.primary),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                keyboardActions = KeyboardActions(onSend = { RunOverlays.sendSteer() }),
                maxLines = 4,
                modifier = Modifier.fillMaxWidth().focusRequester(focus),
            )
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            TextAction(stringResource(R.string.overlay_cancel), c.onSurfaceVariant, RunOverlays::endSteer)
            Spacer(Modifier.width(4.dp))
            TextAction(stringResource(R.string.overlay_send), if (RunOverlays.steerText.isNotBlank()) c.primary else c.onSurfaceVariant, RunOverlays::sendSteer)
        }
    }
}

@Composable
private fun TextAction(text: String, color: Color, onClick: () -> Unit) {
    Text(
        text,
        color = color,
        fontSize = 14.sp,
        fontWeight = FontWeight.SemiBold,
        modifier = Modifier.clip(RoundedCornerShape(50)).clickable(onClick = onClick).padding(horizontal = 16.dp, vertical = 12.dp),
    )
}

// ------------------------------------------------------------------ Result card

/** After a run: rises from the bottom; swipe down, Done or the timeout dismiss it. */
@Composable
internal fun ResultCard() {
    val r = RunOverlays.result ?: return
    val locked = RunOverlays.locked
    val context = LocalContext.current
    val density = LocalDensity.current
    val rise = remember(r) { Animatable(0f) }
    LaunchedEffect(r) { rise.animateTo(1f, tween(260, easing = Emphasized)) }
    var drag by remember(r) { mutableFloatStateOf(0f) }
    val threshold = with(density) { 96.dp.toPx() }
    val c = MaterialTheme.colorScheme
    val status = r.verdict?.status
    val accent = when {
        !r.ok || status == TaskStatus.Failed -> c.error
        status == TaskStatus.NotVerified -> Amber
        else -> Green
    }
    Column(
        Modifier
            .padding(10.dp)
            .fillMaxWidth()
            .heightIn(max = 420.dp)
            .graphicsLayer {
                translationY = (1f - rise.value) * 120.dp.toPx() + drag
                alpha = rise.value
            }
            .shadow(10.dp, RoundedCornerShape(24.dp), ambientColor = accent, spotColor = accent)
            .clip(RoundedCornerShape(24.dp))
            .background(c.surfaceContainer)
            .pointerInput(r) {
                detectVerticalDragGestures(
                    onDragEnd = {
                        if (drag >= threshold) RunOverlays.dismissResult() else drag = 0f
                    },
                    onDragCancel = { drag = 0f },
                ) { change, dy ->
                    change.consume()
                    drag = (drag + dy).coerceAtLeast(0f)
                }
            }
            .padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
            Box(Modifier.size(width = 36.dp, height = 4.dp).clip(RoundedCornerShape(50)).background(c.onSurfaceVariant.copy(alpha = 0.4f)))
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            PhaseIndicator(if (r.ok && status != TaskStatus.Failed) Phase.Finished else Phase.Failed, accent)
            Spacer(Modifier.width(8.dp))
            Text(
                stringResource(
                    when {
                        !r.ok -> R.string.overlay_result_failed
                        status == TaskStatus.Verified -> R.string.overlay_result_verified
                        status == TaskStatus.NotVerified -> R.string.overlay_result_not_verified
                        status == TaskStatus.Failed -> R.string.overlay_result_check_failed
                        locked -> R.string.overlay_result_ready_locked
                        else -> R.string.overlay_result_ready
                    },
                ),
                color = accent,
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.clip(RoundedCornerShape(50)).background(accent.copy(alpha = 0.14f)).padding(horizontal = 10.dp, vertical = 4.dp),
            )
            Spacer(Modifier.weight(1f))
            if (r.text.isNotBlank() && !locked) RoundCopy(onClick = { RunOverlays.copy(context, r.text) })
        }
        // The check's evidence in one line (what was seen, or what could not be confirmed).
        val evidence = r.verdict?.evidence
        if (!evidence.isNullOrBlank() && !locked) {
            Text(
                evidence,
                color = c.onSurfaceVariant,
                fontSize = 13.sp,
                lineHeight = 17.sp,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        // Over the lock screen only the outcome shows: no answer text, no Copy, nothing that opens the app.
        if (r.text.isNotBlank() && !locked) {
            Text(
                r.text,
                style = MaterialTheme.typography.bodyMedium,
                color = c.onSurface,
                modifier = Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()),
            )
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            PillButton(stringResource(R.string.overlay_done), onClick = RunOverlays::dismissResult, primary = false)
            if (locked) return@Row
            if (r.source == RunSource.Bubble) {
                PillButton(stringResource(R.string.overlay_open_chat), onClick = RunOverlays::openResult, primary = true)
            } else {
                PillButton(stringResource(R.string.overlay_open_atom), onClick = RunOverlays::openApp, primary = true)
            }
            if (r.usedScreen) {
                PillButton(stringResource(R.string.overlay_open_screen), onClick = RunOverlays::openScreen, primary = false)
            }
        }
    }
}

@Composable
private fun RoundCopy(onClick: () -> Unit, size: Dp = 44.dp) {
    val label = stringResource(R.string.overlay_copy)
    Box(
        Modifier
            .size(size)
            .clip(CircleShape)
            .background(MaterialTheme.colorScheme.surfaceContainerHigh)
            .clickable(onClick = onClick)
            .semantics { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) {
        Icon(OverlayIcons.Copy, null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.onSurface)
    }
}

// ------------------------------------------------------------------ Edge glow

/**
 * A 3dp line plus a soft halo that follows the display's rounded corners while the agent operates the screen
 * ([drawEdgeGlow], the light the "Hey ATOM" overlay and the assistant use too); a still amber outline while paused.
 * Drawn once after fading in: it requests no frames while the run goes on. [fadeIn] is false when it takes over
 * from the "Hey ATOM" light, which looks the same, so the edge does not dim in between.
 */
@Composable
internal fun EdgeGlow(paused: Boolean, fadeIn: Boolean = true) {
    val fade = remember { Animatable(if (fadeIn) 0f else 1f) }
    LaunchedEffect(Unit) { if (fadeIn) fade.animateTo(1f, tween(420)) }
    val cornerPx = rememberDisplayCorner()
    Canvas(Modifier.fillMaxSize().graphicsLayer { alpha = fade.value }) {
        drawEdgeGlow(cornerPx, strength = EdgeGlowStyle.WORKING, paused = paused)
    }
}
