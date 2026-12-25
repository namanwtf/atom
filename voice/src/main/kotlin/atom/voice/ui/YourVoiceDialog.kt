package atom.voice.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import atom.ui.components.AtomDialog
import atom.ui.components.AtomTextButton
import atom.ui.components.DialogButtons
import atom.voice.R
import atom.voice.YourVoice
import atom.voice.engine.TeachSession
import atom.voice.engine.VoiceTeach
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** The teaching steps, in order. */
private sealed interface Step {
    data object Intro : Step
    data class Listening(val take: Int) : Step
    data class Again(val take: Int, val why: Int) : Step
    data object Saving : Step
    data object Done : Step
    data class Failed(val why: String) : Step
}

/** How many "Hey ATOM"s are taught, and how many extra tries are allowed when one sounds unlike the rest. */
private const val TAKES = 4
private const val EXTRA_TRIES = 3

/**
 * "Teach ATOM your voice": the user says "Hey ATOM" four times, and ATOM keeps the model's windows of their voice
 * (see YourVoice). Nothing is recorded to keep; each take is turned into windows and dropped.
 */
@Composable
internal fun YourVoiceDialog(show: Boolean, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var step by remember { mutableStateOf<Step>(Step.Intro) }
    var level by remember { mutableFloatStateOf(0f) }
    var job by remember { mutableStateOf<Job?>(null) }
    var cancelled by remember { mutableStateOf(false) }

    fun stop() {
        cancelled = true
        job?.cancel()
        job = null
    }

    fun start() {
        cancelled = false
        job = scope.launch {
            val (session, why) = withContext(Dispatchers.IO) { TeachSession.open(context) }
            if (session == null) {
                step = Step.Failed(why ?: "")
                return@launch
            }
            try {
                val takes = ArrayList<VoiceTeach.Take>()
                var extra = 0
                var number = 1
                while (takes.size < TAKES && extra <= EXTRA_TRIES) {
                    step = Step.Listening(number)
                    val audio = withContext(Dispatchers.IO) { session.record({ level = it }, { cancelled }) } ?: return@launch
                    level = 0f
                    when (val r = withContext(Dispatchers.Default) { session.teach.take(audio, seed = takes.size + 1L) }) {
                        is VoiceTeach.Result.Good -> {
                            takes += r.take
                            number = takes.size + 1
                            if (takes.size == TAKES) {
                                // A take unlike the others (a cough, another phrase) is said again.
                                val (good, odd) = session.teach.consistent(takes, YourVoice.center(context))
                                if (odd.isNotEmpty() && extra < EXTRA_TRIES) {
                                    takes.removeAll(odd.toSet())
                                    extra++
                                    number = takes.size + 1
                                    step = Step.Again(number, R.string.speech_voice_again_different)
                                    kotlinx.coroutines.delay(1_200)
                                } else if (good.size >= TAKES - 1) {
                                    takes.retainAll(good.toSet())
                                }
                            }
                        }
                        is VoiceTeach.Result.Bad -> {
                            extra++
                            step = Step.Again(
                                number,
                                when (r.problem) {
                                    VoiceTeach.Problem.NothingHeard -> R.string.speech_voice_again_quiet
                                    VoiceTeach.Problem.TooLong -> R.string.speech_voice_again_long
                                },
                            )
                            kotlinx.coroutines.delay(1_200)
                        }
                    }
                }
                if (takes.size < TAKES - 1) {
                    step = Step.Failed(context.getString(R.string.speech_voice_failed_takes))
                    return@launch
                }
                step = Step.Saving
                val saved = withContext(Dispatchers.IO) {
                    runCatching { YourVoice.save(context, takes.flatMap { it.windows }, takes.size) }
                }
                step = if (saved.isSuccess) Step.Done else Step.Failed(context.getString(R.string.speech_voice_failed_save))
            } finally {
                withContext(kotlinx.coroutines.NonCancellable + Dispatchers.IO) { session.close() }
            }
        }
    }

    DisposableEffect(show) {
        if (show) step = Step.Intro
        onDispose { stop() }
    }

    AtomDialog(
        show = show,
        onDismiss = {
            stop()
            onDismiss()
        },
        title = stringResource(R.string.speech_voice_title),
    ) {
        val c = MaterialTheme.colorScheme
        Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
            val s = step
            val text = when (s) {
                Step.Intro -> stringResource(R.string.speech_voice_intro)
                is Step.Listening -> stringResource(R.string.speech_voice_say, s.take, TAKES)
                is Step.Again -> stringResource(s.why)
                Step.Saving -> stringResource(R.string.speech_voice_saving)
                Step.Done -> stringResource(R.string.speech_voice_done)
                is Step.Failed -> s.why
            }
            Text(text, style = MaterialTheme.typography.bodyLarge, color = c.onSurface, modifier = Modifier.padding(bottom = 16.dp))
            if (s is Step.Listening || s is Step.Again) {
                // One dot per take, filled once said; and the microphone's level while it listens.
                val said = (if (s is Step.Listening) s.take else (s as Step.Again).take) - 1
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    repeat(TAKES) { i ->
                        Box(
                            Modifier.size(12.dp).clip(CircleShape)
                                .background(if (i < said) c.primary else c.surfaceContainerHighest),
                        )
                    }
                }
                Spacer(Modifier.height(16.dp))
                Box(Modifier.fillMaxWidth().height(6.dp).clip(RoundedCornerShape(3.dp)).background(c.surfaceContainerHighest)) {
                    Box(Modifier.fillMaxWidth(level.coerceIn(0.02f, 1f)).height(6.dp).clip(RoundedCornerShape(3.dp)).background(c.primary))
                }
                Spacer(Modifier.height(16.dp))
            }
            when (s) {
                Step.Intro -> DialogButtons(
                    confirmText = stringResource(R.string.speech_voice_start),
                    onConfirm = ::start,
                    dismissText = stringResource(R.string.speech_voice_cancel),
                    onDismiss = onDismiss,
                )
                is Step.Failed -> DialogButtons(
                    confirmText = stringResource(R.string.speech_voice_try_again),
                    onConfirm = ::start,
                    dismissText = stringResource(R.string.speech_voice_close),
                    onDismiss = onDismiss,
                )
                Step.Done -> AtomTextButton(stringResource(R.string.speech_voice_close), onDismiss, Modifier.fillMaxWidth(), primary = true)
                else -> AtomTextButton(
                    stringResource(R.string.speech_voice_cancel),
                    {
                        stop()
                        onDismiss()
                    },
                    Modifier.fillMaxWidth(),
                )
            }
        }
    }
}
