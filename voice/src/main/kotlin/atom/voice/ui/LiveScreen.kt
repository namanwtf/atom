package atom.voice.ui

import android.Manifest
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import atom.ui.components.CircleIconButton
import atom.ui.components.CompactButton
import atom.ui.components.PalMood
import atom.ui.components.PixelLumen
import atom.ui.components.PrimaryButton
import atom.ui.feature.FeatureNav
import atom.voice.R
import atom.voice.audio.MicCapture
import atom.voice.live.Live
import atom.voice.live.LiveCamera
import atom.voice.live.LiveEnd
import atom.voice.live.LiveState
import atom.voice.live.palMood
import kotlinx.coroutines.delay

/**
 * Starts and shows a Live session. The session itself runs in a service, so the user can leave for any app and
 * keep talking; this screen is only the start button, what was said, and why the last one ended.
 */
@Composable
fun LiveScreen(nav: FeatureNav, autostart: Boolean) {
    val context = LocalContext.current
    val state by Live.state.collectAsStateWithLifecycle()
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) Live.start(context.applicationContext) else Live.stopWith(LiveEnd.NoMic)
    }
    fun start() {
        if (MicCapture.hasPermission(context)) Live.start(context.applicationContext)
        else permission.launch(Manifest.permission.RECORD_AUDIO)
    }
    // Start once per visit: rotation or coming back to this screen must not start a session the user ended.
    var autostarted by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(autostart) {
        if (autostart && !autostarted) {
            autostarted = true
            if (!Live.running) start()
        }
    }
    val cameraOn by LiveCamera.on.collectAsStateWithLifecycle()
    val cameraAsk = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) LiveCamera.show(true)
    }
    fun openCamera() {
        if (context.checkSelfPermission(Manifest.permission.CAMERA) == android.content.pm.PackageManager.PERMISSION_GRANTED) LiveCamera.show(true)
        else cameraAsk.launch(Manifest.permission.CAMERA)
    }
    // Which voice Live will use, from the model chosen for ATOM.
    val realtime by produceState<Boolean?>(null) { value = Live.realtimeFor(runCatching { Live.host?.chatProvider() }.getOrNull()) != null }
    BackHandler { nav.back() }

    val c = MaterialTheme.colorScheme
    Column(
        Modifier.fillMaxSize().background(c.background).safeDrawingPadding().padding(horizontal = 20.dp),
    ) {
        Row(Modifier.fillMaxWidth().padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            CircleIconButton(Icons.AutoMirrored.Filled.ArrowBack, null, onClick = { nav.back() })
            Spacer(Modifier.width(14.dp))
            Text(stringResource(R.string.live_title), style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
        }

        Column(
            Modifier.weight(1f).fillMaxWidth().padding(top = 20.dp).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            val showCamera = cameraOn && state is LiveState.On
            if (showCamera) {
                LiveCameraView(Modifier.fillMaxWidth().aspectRatio(3f / 4f).clip(RoundedCornerShape(20.dp)))
            } else {
                Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                    PixelLumen(palMood(state) ?: PalMood.Asleep, Modifier.size(132.dp))
                }
            }
            val engine = (state as? LiveState.On)?.realtime ?: realtime
            engine?.let {
                Text(
                    stringResource(if (it) R.string.live_engine_realtime else R.string.live_engine_chat),
                    style = MaterialTheme.typography.labelLarge,
                    color = c.onSurfaceVariant,
                    modifier = Modifier.fillMaxWidth(),
                    textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                )
            }
            when (val s = state) {
                is LiveState.On -> {
                    Status(s)
                    // Real-time voices see the camera as it moves; other models get the picture with each thing said.
                    run {
                        CompactButton(
                            stringResource(if (cameraOn) R.string.live_camera_off else R.string.live_camera_on),
                            onClick = { if (cameraOn) LiveCamera.show(false) else openCamera() },
                            primary = false,
                        )
                    }
                    if (s.heard.isNotBlank()) {
                        Label(stringResource(R.string.live_you))
                        Text(s.heard.trim(), style = MaterialTheme.typography.headlineSmall, color = c.onSurface)
                    }
                    if (s.said.isNotBlank()) {
                        Label(stringResource(R.string.live_atom))
                        Text(s.said.trim(), style = MaterialTheme.typography.bodyLarge, color = c.onSurface.copy(alpha = 0.92f), maxLines = 10, overflow = TextOverflow.Ellipsis)
                    }
                }
                LiveState.Connecting -> Text(stringResource(R.string.live_connecting), style = MaterialTheme.typography.titleMedium, color = c.onSurfaceVariant)
                is LiveState.Ended -> {
                    Text(endText(s), style = MaterialTheme.typography.bodyLarge, color = if (s.reason.normal) c.onSurface else c.error)
                    if (s.reason == LiveEnd.NoKey || s.reason == LiveEnd.NoModel) {
                        CompactButton(stringResource(R.string.live_open_settings), onClick = { nav.open(VoiceRoutes.SETTINGS) }, primary = false)
                    }
                    Intro()
                }
                LiveState.Off -> Intro()
            }
        }

        Box(Modifier.fillMaxWidth().padding(vertical = 16.dp)) {
            if (state is LiveState.On || state is LiveState.Connecting) PrimaryButton(stringResource(R.string.live_stop), onClick = { Live.stop() })
            else PrimaryButton(stringResource(R.string.live_start), onClick = { start() })
        }
    }
}

@Composable
private fun Intro() {
    val c = MaterialTheme.colorScheme
    Text(stringResource(R.string.live_intro), style = MaterialTheme.typography.bodyLarge, color = c.onSurface)
    Text(stringResource(R.string.live_privacy), style = MaterialTheme.typography.bodyMedium, color = c.onSurfaceVariant)
}

@Composable
private fun Status(s: LiveState.On) {
    val c = MaterialTheme.colorScheme
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(s.endsAt) {
        while (true) {
            now = System.currentTimeMillis()
            delay(1_000)
        }
    }
    val pulse by rememberInfiniteTransition(label = "live").animateFloat(
        initialValue = 0.85f, targetValue = 1.15f,
        animationSpec = infiniteRepeatable(tween(900), RepeatMode.Reverse), label = "pulse",
    )
    val left = ((s.endsAt - now).coerceAtLeast(0) / 1000).toInt()
    val text = when {
        s.doing != null -> stringResource(R.string.live_working, s.doing.replace('_', ' '))
        s.speaking -> stringResource(R.string.live_talking)
        else -> stringResource(R.string.live_listening)
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(12.dp).scale(pulse).clip(CircleShape).background(if (s.doing != null) c.tertiary else c.primary))
        Spacer(Modifier.width(10.dp))
        Text(text, style = MaterialTheme.typography.titleMedium, color = c.onSurface, modifier = Modifier.weight(1f))
        Text(stringResource(R.string.live_time_left, left / 60, left % 60), style = MaterialTheme.typography.bodyMedium, color = c.onSurfaceVariant)
    }
    Spacer(Modifier.height(4.dp))
}

@Composable
private fun endText(s: LiveState.Ended): String = when (s.reason) {
    LiveEnd.Stopped -> stringResource(R.string.live_end_stopped)
    LiveEnd.TimeUp -> stringResource(R.string.live_end_time)
    LiveEnd.Quiet -> stringResource(R.string.live_end_quiet)
    LiveEnd.NoKey -> stringResource(R.string.live_end_no_key)
    LiveEnd.NoMic -> stringResource(R.string.live_end_no_mic)
    LiveEnd.NoModel -> stringResource(R.string.live_end_no_model)
    LiveEnd.Failed -> stringResource(R.string.live_end_failed, s.detail ?: "?")
}

@Composable
private fun Label(text: String) {
    Text(text.uppercase(), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
}
