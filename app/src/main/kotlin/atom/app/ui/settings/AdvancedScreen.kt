package atom.app.ui.settings

import android.content.ClipboardManager
import android.content.Intent
import android.widget.Toast
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Article
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.JoinLeft
import androidx.compose.material.icons.automirrored.rounded.Notes
import androidx.compose.material.icons.rounded.PanTool
import androidx.compose.material.icons.rounded.PauseCircle
import androidx.compose.material.icons.rounded.Repeat
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material.icons.rounded.School
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import atom.app.R
import atom.app.agent.LearnedSteps
import atom.app.agent.RoutineInstallActivity
import atom.app.agent.RoutineShare
import atom.app.data.AppSettings
import atom.core.agent.LimitOverrides
import atom.ui.components.ArrowRow
import atom.ui.components.AtomRow
import atom.ui.components.DropdownRow
import atom.ui.components.Group
import atom.ui.components.LargeTitleScreen
import atom.ui.components.SectionLabel
import atom.ui.components.SwitchRow
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Settings > Advanced: limits for power users. Every row starts on "Auto (recommended)", where the value follows the
 * selected model (its context window and output limit; small on-device models keep their tight limits).
 */
@Composable
fun AdvancedScreen(vm: SettingsViewModel, onBack: () -> Unit) {
    val settings by vm.settings.collectAsStateWithLifecycle()
    val limits = (settings ?: AppSettings()).limits
    val auto = stringResource(R.string.adv_auto)
    val save: (LimitOverrides) -> Unit = vm::setLimits

    LargeTitleScreen(title = stringResource(R.string.adv_title), onBack = onBack) {
        item(key = "intro") {
            Text(
                stringResource(R.string.adv_intro),
                style = MiuixTheme.textStyles.body2,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
            )
        }
        item(key = "h-model") { SectionLabel(stringResource(R.string.adv_section_model)) }
        item(key = "g-model") {
            Group {
                Choice(
                    title = stringResource(R.string.adv_max_output),
                    summary = stringResource(R.string.adv_max_output_sub),
                    auto = auto,
                    values = listOf(8_192, 16_384, 32_768, 65_536, 131_072),
                    label = { tokens(it) },
                    selected = limits.maxOutputTokens,
                    icon = Icons.AutoMirrored.Rounded.Notes,
                ) { save(limits.copy(maxOutputTokens = it)) }
                Choice(
                    title = stringResource(R.string.adv_max_steps),
                    summary = stringResource(R.string.adv_max_steps_sub),
                    auto = auto,
                    values = listOf(50, 100, 200, 800, 1_500),
                    label = { "$it" },
                    selected = limits.maxSteps,
                    icon = Icons.Rounded.Repeat,
                ) { save(limits.copy(maxSteps = it)) }
                Choice(
                    title = stringResource(R.string.adv_tool_result),
                    summary = stringResource(R.string.adv_tool_result_sub),
                    auto = auto,
                    values = listOf(8_000, 16_000, 32_000, 64_000, 128_000),
                    label = { stringResource(R.string.adv_chars, "%,d".format(it)) },
                    selected = limits.toolResultChars,
                    icon = Icons.AutoMirrored.Rounded.Article,
                ) { save(limits.copy(toolResultChars = it)) }
                Choice(
                    title = stringResource(R.string.adv_images),
                    summary = stringResource(R.string.adv_images_sub),
                    auto = auto,
                    values = listOf(1, 2, 4, 6, 12),
                    label = { "$it" },
                    selected = limits.imagesKept,
                    icon = Icons.Rounded.Image,
                ) { save(limits.copy(imagesKept = it)) }
            }
        }
        item(key = "h-time") { SectionLabel(stringResource(R.string.adv_section_time)) }
        item(key = "g-time") {
            Group {
                Choice(
                    title = stringResource(R.string.adv_subagent),
                    summary = stringResource(R.string.adv_subagent_sub),
                    auto = auto,
                    values = listOf(5, 10, 30, 60),
                    label = { minutes(it) },
                    selected = limits.subagentMinutes,
                    icon = Icons.Rounded.JoinLeft,
                ) { save(limits.copy(subagentMinutes = it)) }
                Choice(
                    title = stringResource(R.string.adv_approval),
                    summary = stringResource(R.string.adv_approval_sub),
                    auto = auto,
                    values = listOf(1, 5, 30, 60),
                    label = { minutes(it) },
                    selected = limits.approvalWaitMinutes,
                    icon = Icons.Rounded.PanTool,
                ) { save(limits.copy(approvalWaitMinutes = it)) }
                SwitchRow(
                    title = stringResource(R.string.adv_approval_pause),
                    summary = stringResource(R.string.adv_approval_pause_sub),
                    checked = limits.approvalPausesRun,
                    onCheckedChange = { save(limits.copy(approvalPausesRun = it)) },
                    icon = Icons.Rounded.PauseCircle,
                )
                Choice(
                    title = stringResource(R.string.adv_task),
                    summary = stringResource(R.string.adv_task_sub),
                    auto = auto,
                    values = listOf(5, 10, 30, 60),
                    label = { minutes(it) },
                    selected = limits.taskMinutes,
                    icon = Icons.Rounded.Schedule,
                ) { save(limits.copy(taskMinutes = it)) }
            }
        }
        item(key = "h-learned") { SectionLabel(stringResource(R.string.adv_section_learned)) }
        item(key = "g-learned") { LearnedStepsRow() }
    }
}

/**
 * The steps ATOM kept from tasks it checked and found done: each routine with what it was for, the apps and steps,
 * a button that forgets that one, and a row that forgets them all. Read on open and after each change (a task
 * finishing meanwhile shows up the next time the screen opens).
 */
@Composable
private fun LearnedStepsRow() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var routines by remember { mutableStateOf<List<LearnedSteps.Routine>?>(null) }
    LaunchedEffect(Unit) { routines = withContext(Dispatchers.IO) { LearnedSteps.all(context) } }
    val list = routines
    val n = list?.size
    Group {
        list.orEmpty().forEach { r ->
            AtomRow(
                title = LearnedSteps.title(r),
                summary = stringResource(R.string.adv_learned_item, r.apps.joinToString(", "), r.steps.joinToString(" → ")).let {
                    // Steps that failed last time are dropped if they fail again; the user sees which ones.
                    if (r.misses > 0) stringResource(R.string.adv_learned_missed, it) else it
                }.let { if (r.shared) stringResource(R.string.adv_learned_shared, it) else it },
                end = {
                    val intro = stringResource(R.string.routine_share_intro, RoutineShare.request(r), r.apps.joinToString(", "))
                    IconButton(
                        onClick = {
                            val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, RoutineShare.message(r, intro))
                            runCatching { context.startActivity(Intent.createChooser(send, null).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
                        },
                        modifier = Modifier.align(Alignment.CenterVertically),
                    ) {
                        Icon(
                            Icons.Rounded.Share,
                            stringResource(R.string.adv_learned_share),
                            Modifier.size(20.dp),
                            tint = MiuixTheme.colorScheme.onSurfaceVariantActions,
                        )
                    }
                    IconButton(
                        onClick = {
                            scope.launch {
                                routines = withContext(Dispatchers.IO) {
                                    LearnedSteps.remove(context, r)
                                    LearnedSteps.all(context)
                                }
                            }
                        },
                        modifier = Modifier.align(Alignment.CenterVertically),
                    ) {
                        Icon(
                            Icons.Rounded.Close,
                            stringResource(R.string.adv_learned_remove),
                            Modifier.size(20.dp),
                            tint = MiuixTheme.colorScheme.onSurfaceVariantActions,
                        )
                    }
                },
            )
        }
        // A routine someone sent: read from the clipboard on this tap only, then every step is shown before it is added.
        ArrowRow(
            title = stringResource(R.string.adv_learned_add),
            summary = stringResource(R.string.adv_learned_add_sub),
            onClick = {
                val clip = context.getSystemService(ClipboardManager::class.java)?.primaryClip
                val text = clip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(context)?.toString().orEmpty()
                if (RoutineShare.carries(text)) {
                    RoutineInstallActivity.start(context, text)
                } else {
                    Toast.makeText(context, R.string.routine_share_unreadable, Toast.LENGTH_LONG).show()
                }
            },
            icon = Icons.Rounded.Add,
        )
        ArrowRow(
            title = stringResource(R.string.adv_learned_clear),
            summary = when (n) {
                null -> null
                0 -> stringResource(R.string.adv_learned_none)
                else -> pluralStringResource(R.plurals.adv_learned_count, n, n)
            },
            onClick = if (n != null && n > 0) {
                {
                    scope.launch {
                        withContext(Dispatchers.IO) { LearnedSteps.clear(context) }
                        routines = emptyList()
                    }
                }
            } else {
                null
            },
            enabled = n != null && n > 0,
            icon = Icons.Rounded.School,
        )
    }
}

/** A dropdown whose first entry is "Auto (recommended)" (null); a saved value that is not listed still shows. */
@Composable
private fun Choice(
    title: String,
    summary: String,
    auto: String,
    values: List<Int>,
    label: @Composable (Int) -> String,
    selected: Int?,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    onSelect: (Int?) -> Unit,
) {
    val choices: List<Int?> = listOf<Int?>(null) + (values + listOfNotNull(selected)).distinct().sorted()
    val items = choices.map { if (it == null) auto else label(it) }
    DropdownRow(
        title = title,
        items = items,
        selectedIndex = choices.indexOf(selected).coerceAtLeast(0),
        onSelect = { i -> onSelect(choices[i]) },
        icon = icon,
        summary = summary,
    )
}

@Composable
private fun minutes(n: Int): String = stringResource(R.string.adv_minutes, n)

private fun tokens(n: Int): String = if (n % 1_024 == 0) "${n / 1_024}K tokens" else "%,d tokens".format(n)
