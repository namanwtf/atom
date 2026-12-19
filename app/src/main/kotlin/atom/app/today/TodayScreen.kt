@file:OptIn(ExperimentalMaterial3Api::class)

package atom.app.today

import android.Manifest
import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.AlarmClock
import android.provider.CalendarContract
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Alarm
import androidx.compose.material.icons.rounded.Call
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ChatBubble
import androidx.compose.material.icons.rounded.Event
import androidx.compose.material.icons.rounded.Notifications
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TimePicker
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import atom.app.R
import atom.ui.components.ArrowRow
import atom.ui.components.AtomRow
import atom.ui.components.Group
import atom.ui.components.LargeTitleScreen
import atom.ui.components.RowValue
import atom.ui.components.SectionLabel
import atom.ui.components.SwitchRow
import java.time.ZoneId
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.theme.MiuixTheme

/** What the Today screen draws. */
data class TodayUi(
    val model: TodayModel,
    val now: Long,
    val zone: ZoneId,
    val use24h: Boolean,
    val briefOn: Boolean,
    val briefMinute: Int,
    val storyOn: Boolean = false,
    val story: List<StoryLine> = emptyList(),
    /** A story was asked for and none came (no model, or the call failed). */
    val storyFailed: Boolean = false,
    val notificationsOn: Boolean = true,
    /** Reminders set from "Asked of you", by [Ask.key]. */
    val reminders: Map<String, Long> = emptyMap(),
)

class TodayViewModel(private val app: Context) : ViewModel() {
    private val prefs = TodayPrefs(app)
    private val _ui = MutableStateFlow<TodayUi?>(null)
    val ui: StateFlow<TodayUi?> = _ui.asStateFlow()

    /** "Since the user last looked" is fixed when the screen opens, so results stay listed while it is open. */
    private var seenBefore: Long? = null
    private var lastInputs: TodayInputs? = null

    /** True while the day's story is being written. */
    val writing: StateFlow<Boolean> = DayStories.writing

    fun load() {
        viewModelScope.launch {
            val seen = seenBefore ?: prefs.seenAt.also { seenBefore = it }
            val (inputs, model) = runCatching { TodaySource.model(app, seen) }.getOrNull() ?: return@launch
            lastInputs = inputs
            _ui.value = TodayUi(
                model, inputs.now, inputs.zone, TodaySource.use24h(app), prefs.briefOn, prefs.briefMinute,
                storyOn = prefs.storyOn, story = DayStories.cached(app), notificationsOn = inputs.notices != null,
                reminders = withContext(Dispatchers.IO) { TodayReminders.times(app) },
            )
            withContext(Dispatchers.IO) {
                prefs.seenAt = inputs.now
                // The widget shows the same data; one redraw while the user is here keeps the two in step.
                TodayWidgets.refresh(app)
            }
            writeStory(inputs, force = false)
        }
    }

    private suspend fun writeStory(inputs: TodayInputs, force: Boolean) {
        val wasEmpty = prefs.storyAt <= 0L
        val lines = DayStories.refresh(app, inputs, force)
        if (lines != null) {
            _ui.value = _ui.value?.copy(story = lines, storyFailed = false)
        } else if ((force || wasEmpty) && prefs.storyOn && prefs.storyAt <= 0L && inputs.notices?.isNotEmpty() == true) {
            _ui.value = _ui.value?.copy(storyFailed = true)
        }
    }

    fun refreshStory() {
        val inputs = lastInputs ?: return
        viewModelScope.launch { writeStory(inputs, force = true) }
    }

    /** The booking was dismissed (or handed to the calendar without calendar access): it leaves the list and stays gone. */
    fun handleBooking(key: String) {
        prefs.handleBooking(key)
        _ui.value = _ui.value?.let { u -> u.copy(model = u.model.copy(bookings = u.model.bookings.filter { it.key != key })) }
    }

    /** Reminds the user of [ask] at the time [Asks.remindAt] picks, or cancels the reminder already set. */
    fun toggleReminder(ask: Ask) {
        val u = _ui.value ?: return
        viewModelScope.launch {
            val next = withContext(Dispatchers.IO) {
                if (ask.key in u.reminders) TodayReminders.cancel(app, ask.key)
                else TodayReminders.set(app, ask, Asks.remindAt(ask, System.currentTimeMillis(), u.zone))
                TodayReminders.times(app)
            }
            _ui.value = _ui.value?.copy(reminders = next)
        }
    }

    /** The ask is done: it leaves the list and stays gone, and its reminder is dropped. */
    fun handleAsk(key: String) {
        prefs.handleAsk(key)
        _ui.value = _ui.value?.let { u -> u.copy(model = u.model.copy(asks = u.model.asks.filter { it.key != key }), reminders = u.reminders - key) }
        viewModelScope.launch(Dispatchers.IO) { TodayReminders.cancel(app, key) }
    }

    fun setStory(on: Boolean) {
        if (on) prefs.storyOn = true else DayStories.turnOff(app)
        _ui.value = _ui.value?.copy(storyOn = on, story = if (on) DayStories.cached(app) else emptyList(), storyFailed = false)
        if (on) lastInputs?.let { i -> viewModelScope.launch { writeStory(i, force = true) } }
    }

    fun setBrief(on: Boolean) {
        prefs.briefOn = on
        if (on) MorningBrief.ensureChannel(app)
        _ui.value = _ui.value?.copy(briefOn = on)
        viewModelScope.launch(Dispatchers.IO) { TodayAlarms.sync(app) }
    }

    fun setBriefMinute(minute: Int) {
        prefs.briefMinute = minute
        _ui.value = _ui.value?.copy(briefMinute = minute)
        viewModelScope.launch(Dispatchers.IO) { TodayAlarms.sync(app) }
    }
}

/**
 * Today: the user's next events, chats waiting, missed calls and what ATOM has coming up, each section hidden when
 * empty. A row's tap hands off to the chat with a prompt ready to send ([onCompose]); its end button opens the item
 * itself. A section's action starts a new chat at once ([onAsk]).
 */
@Composable
fun TodayScreen(
    vm: TodayViewModel,
    onBack: () -> Unit,
    onCompose: (String) -> Unit,
    onAsk: (String) -> Unit,
    onOpenRoute: (String) -> Unit,
    onOpenConversation: (String) -> Unit,
) {
    val context = LocalContext.current
    val ui by vm.ui.collectAsStateWithLifecycle()
    val writing by vm.writing.collectAsStateWithLifecycle()
    // Today has nothing to type into: a keyboard left open by the chat would cover half the list and take the
    // swipes meant to scroll it.
    val keyboard = LocalSoftwareKeyboardController.current
    val focus = LocalFocusManager.current
    LaunchedEffect(Unit) {
        focus.clearFocus(force = true)
        keyboard?.hide()
    }
    // Reloaded each time the screen comes back (from the calendar app, a permission page, a chat).
    LifecycleResumeEffect(Unit) {
        vm.load()
        onPauseOrDispose {}
    }
    val calendarAsk = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) vm.load() else openAppSettings(context)
    }
    val notifyAsk = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted -> if (granted) vm.setBrief(true) }
    var pickTime by remember { mutableStateOf(false) }

    LargeTitleScreen(title = stringResource(R.string.today_title), onBack = onBack) {
        val u = ui ?: return@LargeTitleScreen
        val m = u.model
        item(key = "date") {
            Text(
                TodayFormat.day(u.now, u.zone),
                style = MiuixTheme.textStyles.body2,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
            )
        }
        if (m.isEmpty && !m.calendarNudge && !m.notificationNudge) {
            item(key = "nothing") {
                Group(Modifier.padding(top = 8.dp)) { AtomRow(title = stringResource(R.string.today_nothing)) }
            }
        }

        if (u.notificationsOn) {
            if (!u.storyOn) {
                item(key = "g-story-offer") {
                    Group(Modifier.padding(top = 8.dp)) {
                        AtomRow(
                            title = stringResource(R.string.today_story_offer),
                            summary = stringResource(R.string.today_story_offer_summary),
                            onClick = { vm.setStory(true) },
                            end = { Box(Modifier.align(Alignment.CenterVertically)) { RowValue(stringResource(R.string.today_story_turn_on)) } },
                        )
                    }
                }
            } else {
                item(key = "h-story") {
                    Header(stringResource(R.string.today_story), stringResource(R.string.today_story_refresh).takeIf { !writing }) { vm.refreshStory() }
                }
                item(key = "g-story") {
                    Group {
                        when {
                            u.story.isNotEmpty() -> u.story.forEach { line ->
                                AtomRow(
                                    title = line.text,
                                    summary = line.app,
                                    onClick = { onCompose(TodayPrompts.story(line)) },
                                    end = {
                                        line.packageName?.let { pkg ->
                                            EndButton(Icons.Rounded.Notifications, stringResource(R.string.today_open_app, line.app)) { openApp(context, pkg) }
                                        }
                                    },
                                )
                            }
                            writing -> AtomRow(title = stringResource(R.string.today_story_writing))
                            u.storyFailed -> AtomRow(title = stringResource(R.string.today_story_no_model))
                            else -> AtomRow(title = stringResource(R.string.today_story_nothing))
                        }
                    }
                }
            }
        }

        if (m.nextUp.isNotEmpty() || m.calendarNudge) {
            item(key = "h-next") {
                Header(stringResource(R.string.today_next_up), stringResource(R.string.today_plan_day).takeIf { m.nextUp.isNotEmpty() }) {
                    onAsk(TodayPrompts.PLAN_DAY)
                }
            }
            item(key = "g-next") {
                Group {
                    if (m.calendarNudge) {
                        Nudge(Icons.Rounded.Event, stringResource(R.string.today_allow_calendar)) {
                            calendarAsk.launch(Manifest.permission.READ_CALENDAR)
                        }
                    }
                    m.clashes.forEach { c ->
                        AtomRow(
                            title = stringResource(R.string.today_clash, c.first, c.second),
                            icon = Icons.Rounded.Warning,
                            summary = stringResource(
                                R.string.today_clash_summary,
                                TodayFormat.clock(c.from, u.zone, u.use24h),
                                TodayFormat.clock(c.until, u.zone, u.use24h),
                            ),
                            onClick = { onAsk(TodayPrompts.clash(c, u.zone, u.use24h)) },
                        )
                    }
                    m.nextUp.forEach { e ->
                        val time = when {
                            e.allDay -> stringResource(R.string.today_all_day)
                            e.now -> stringResource(R.string.today_now_until, TodayFormat.clock(e.end, u.zone, u.use24h))
                            else -> TodayFormat.clock(e.begin, u.zone, u.use24h)
                        }
                        AtomRow(
                            title = e.title,
                            summary = listOfNotNull(time, e.location).joinToString(" · "),
                            onClick = { onCompose(TodayPrompts.prepare(e, u.zone, u.use24h)) },
                            end = { EndButton(Icons.Rounded.Event, stringResource(R.string.today_open_calendar)) { openEvent(context, e) } },
                        )
                    }
                }
            }
        }

        if (m.bookings.isNotEmpty()) {
            item(key = "h-bookings") { Header(stringResource(R.string.today_bookings), null) {} }
            item(key = "g-bookings") {
                Group {
                    m.bookings.forEach { b ->
                        AtomRow(
                            title = b.title,
                            summary = stringResource(R.string.today_booking_summary, TodayFormat.bookingWhen(b, u.now, u.zone, u.use24h), b.app),
                            // With calendar access, a saved booking leaves on its own (it is found in the calendar) and a cancelled one
                            // stays; without it, ATOM cannot tell, so the booking leaves once the calendar opens.
                            onClick = { if (addToCalendar(context, b) && !canReadCalendar(context)) vm.handleBooking(b.key) },
                            end = {
                                Box(Modifier.align(Alignment.CenterVertically)) { RowValue(stringResource(R.string.today_booking_add)) }
                                EndButton(Icons.Rounded.Close, stringResource(R.string.today_booking_dismiss)) { vm.handleBooking(b.key) }
                            },
                        )
                    }
                }
            }
        }

        if (m.asks.isNotEmpty()) {
            item(key = "h-asks") { Header(stringResource(R.string.today_asks), null) {} }
            item(key = "g-asks") {
                Group {
                    m.asks.forEach { a ->
                        val reminder = u.reminders[a.key]
                        AtomRow(
                            title = a.person,
                            summary = stringResource(R.string.today_ask_summary, a.text, a.app),
                            onClick = { openApp(context, a.packageName) },
                            end = {
                                if (reminder != null) {
                                    Box(Modifier.align(Alignment.CenterVertically)) {
                                        RowValue(stringResource(R.string.today_ask_reminder, TodayFormat.clockOrDay(reminder, u.now, u.zone, u.use24h)))
                                    }
                                }
                                EndButton(
                                    Icons.Rounded.Alarm,
                                    if (reminder != null) stringResource(R.string.today_ask_unremind, TodayFormat.clockOrDay(reminder, u.now, u.zone, u.use24h))
                                    else stringResource(R.string.today_ask_remind),
                                ) { vm.toggleReminder(a) }
                                EndButton(Icons.Rounded.Close, stringResource(R.string.today_ask_done)) { vm.handleAsk(a.key) }
                            },
                        )
                    }
                }
            }
        }

        if (m.messages.isNotEmpty() || m.notificationNudge) {
            item(key = "h-chats") {
                Header(stringResource(R.string.today_messages), stringResource(R.string.today_summarise).takeIf { m.messages.isNotEmpty() }) {
                    onAsk(TodayPrompts.SUMMARISE_CHATS)
                }
            }
            item(key = "g-chats") {
                Group {
                    if (m.notificationNudge) {
                        Nudge(Icons.Rounded.Notifications, stringResource(R.string.today_allow_notifications)) {
                            runCatching { context.startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
                        }
                    }
                    m.messages.forEach { g ->
                        val who = "${g.person} · ${g.app}"
                        AtomRow(
                            title = if (g.count > 1) stringResource(R.string.today_chat_count, who, g.count) else who,
                            summary = g.preview.ifBlank { null },
                            onClick = { onCompose(TodayPrompts.reply(g)) },
                            end = {
                                Box(Modifier.align(Alignment.CenterVertically)) { RowValue(TodayFormat.clockOrDay(g.at, u.now, u.zone, u.use24h)) }
                                EndButton(Icons.Rounded.ChatBubble, stringResource(R.string.today_open_app, g.app)) { openApp(context, g.packageName) }
                            },
                        )
                    }
                }
            }
        }

        if (m.apps.isNotEmpty()) {
            item(key = "h-apps") { Header(stringResource(R.string.today_apps), null) {} }
            item(key = "g-apps") {
                Group {
                    m.apps.forEach { a ->
                        AtomRow(
                            title = if (a.count > 1) stringResource(R.string.today_app_count, a.app, a.count) else a.app,
                            summary = listOf(a.title, a.preview).filter { it.isNotBlank() }.distinct().joinToString(": ").ifBlank { null },
                            onClick = { onCompose(TodayPrompts.app(a)) },
                            end = {
                                Box(Modifier.align(Alignment.CenterVertically)) { RowValue(TodayFormat.clockOrDay(a.at, u.now, u.zone, u.use24h)) }
                                EndButton(Icons.Rounded.Notifications, stringResource(R.string.today_open_app, a.app)) { openApp(context, a.packageName) }
                            },
                        )
                    }
                }
            }
        }

        if (m.missedCalls.isNotEmpty()) {
            item(key = "h-calls") { Header(stringResource(R.string.today_missed_calls), null) {} }
            item(key = "g-calls") {
                Group {
                    m.missedCalls.forEach { c ->
                        val time = TodayFormat.clock(c.at, u.zone, u.use24h)
                        AtomRow(
                            title = c.who,
                            summary = if (c.count > 1) stringResource(R.string.today_call_count, time, c.count) else time,
                            onClick = { onCompose(TodayPrompts.callBack(c)) },
                            end = { EndButton(Icons.Rounded.Call, stringResource(R.string.today_call_back)) { dial(context, c.number) } },
                        )
                    }
                }
            }
        }

        if (m.atom.isNotEmpty()) {
            item(key = "h-atom") { Header(stringResource(R.string.today_from_atom), null) {} }
            item(key = "g-atom") {
                Group {
                    m.atom.forEach { r ->
                        val at = TodayFormat.clockOrDay(r.at, u.now, u.zone, u.use24h)
                        when (r) {
                            is AtomItem.Task -> ArrowRow(
                                title = r.name,
                                summary = stringResource(R.string.today_task_runs, at),
                                icon = Icons.Rounded.Schedule,
                                onClick = { onOpenRoute("automation/task/${r.id}") },
                            )
                            is AtomItem.Alarm -> ArrowRow(
                                title = stringResource(R.string.today_alarm),
                                summary = at,
                                icon = Icons.Rounded.Alarm,
                                onClick = { runCatching { context.startActivity(Intent(AlarmClock.ACTION_SHOW_ALARMS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } },
                            )
                            is AtomItem.Result -> ArrowRow(
                                title = r.name,
                                summary = stringResource(if (r.failed) R.string.today_result_failed else R.string.today_result_done, at),
                                icon = Icons.Rounded.Schedule,
                                onClick = { r.conversationId?.let(onOpenConversation) ?: onOpenRoute("automation/task/${r.taskId}") },
                            )
                        }
                    }
                }
            }
        }

        item(key = "h-brief") { SectionLabel(stringResource(R.string.today_brief_section)) }
        item(key = "g-brief") {
            Group {
                SwitchRow(
                    title = stringResource(R.string.today_brief_title),
                    summary = stringResource(R.string.today_brief_summary),
                    checked = u.briefOn,
                    onCheckedChange = { on ->
                        val needsAsk = on && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                            context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED
                        if (needsAsk) notifyAsk.launch(Manifest.permission.POST_NOTIFICATIONS) else vm.setBrief(on)
                    },
                )
                ArrowRow(
                    title = stringResource(R.string.today_brief_time),
                    value = TodayFormat.clock(DailyTime.next(u.now, u.briefMinute, u.zone), u.zone, u.use24h),
                    enabled = u.briefOn,
                    onClick = { pickTime = true },
                )
                SwitchRow(
                    title = stringResource(R.string.today_story_switch),
                    summary = stringResource(R.string.today_story_switch_summary),
                    checked = u.storyOn,
                    onCheckedChange = vm::setStory,
                )
            }
        }
    }

    val u = ui
    if (pickTime && u != null) {
        TimeDialog(u.briefMinute, u.use24h, onDismiss = { pickTime = false }) {
            vm.setBriefMinute(it)
            pickTime = false
        }
    }
}

/** A section title with an optional action on the right ("Summarise"). */
@Composable
private fun Header(text: String, action: String?, onAction: () -> Unit) {
    Row(verticalAlignment = Alignment.Bottom) {
        SectionLabel(text, Modifier.weight(1f))
        if (action != null) {
            Text(
                action,
                style = MiuixTheme.textStyles.body2,
                fontWeight = FontWeight.Medium,
                color = MiuixTheme.colorScheme.primary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .padding(end = 8.dp, bottom = 4.dp)
                    .clip(MaterialTheme.shapes.small)
                    .clickable(onClick = onAction)
                    .padding(horizontal = 8.dp, vertical = 4.dp),
            )
        }
    }
}

/** The one-line permission nudge: icon, sentence and Allow. */
@Composable
private fun Nudge(icon: ImageVector, text: String, onAllow: () -> Unit) {
    AtomRow(
        title = text,
        icon = icon,
        onClick = onAllow,
        end = {
            Box(Modifier.align(Alignment.CenterVertically)) {
                Text(stringResource(R.string.today_allow), style = MiuixTheme.textStyles.body2, fontWeight = FontWeight.SemiBold, color = MiuixTheme.colorScheme.primary)
            }
        },
    )
}

@Composable
private fun RowScope.EndButton(icon: ImageVector, description: String, onClick: () -> Unit) {
    IconButton(onClick = onClick, modifier = Modifier.align(Alignment.CenterVertically)) {
        Icon(icon, description, Modifier.size(20.dp), tint = MiuixTheme.colorScheme.onSurfaceVariantActions)
    }
}

@Composable
private fun TimeDialog(minuteOfDay: Int, use24h: Boolean, onDismiss: () -> Unit, onPick: (Int) -> Unit) {
    val state = rememberTimePickerState(minuteOfDay / 60, minuteOfDay % 60, is24Hour = use24h)
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        confirmButton = {
            TextButton({ onPick(state.hour * 60 + state.minute) }) {
                Text(stringResource(R.string.today_set), color = MaterialTheme.colorScheme.onSurface)
            }
        },
        dismissButton = {
            TextButton(onDismiss) {
                Text(stringResource(R.string.today_cancel), color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        },
        text = { TimePicker(state) },
    )
}

private fun openEvent(context: Context, e: EventRow) {
    val intent = Intent(Intent.ACTION_VIEW, ContentUris.withAppendedId(CalendarContract.Events.CONTENT_URI, e.id))
        .putExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, e.begin)
        .putExtra(CalendarContract.EXTRA_EVENT_END_TIME, e.end)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    runCatching { context.startActivity(intent) }
}

/** Opens the calendar app's new-event screen filled in; the user saves it there. False when no calendar app took it. */
private fun addToCalendar(context: Context, b: Booking): Boolean {
    val end = if (b.allDay) b.start + 24 * 3_600_000L else b.start + 2 * 3_600_000L
    val intent = Intent(Intent.ACTION_INSERT, CalendarContract.Events.CONTENT_URI)
        .putExtra(CalendarContract.Events.TITLE, b.title)
        .putExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, b.start)
        .putExtra(CalendarContract.EXTRA_EVENT_END_TIME, end)
        .putExtra(CalendarContract.EXTRA_EVENT_ALL_DAY, b.allDay)
        .putExtra(CalendarContract.Events.DESCRIPTION, b.detail.take(2_000))
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    return runCatching { context.startActivity(intent) }.isSuccess
}

private fun canReadCalendar(context: Context) =
    androidx.core.content.ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CALENDAR) ==
        android.content.pm.PackageManager.PERMISSION_GRANTED

private fun openApp(context: Context, packageName: String) {
    val launch = context.packageManager.getLaunchIntentForPackage(packageName) ?: return
    runCatching { context.startActivity(launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
}

private fun dial(context: Context, number: String) {
    runCatching { context.startActivity(Intent(Intent.ACTION_DIAL, Uri.parse("tel:" + Uri.encode(number))).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
}

private fun openAppSettings(context: Context) {
    runCatching {
        context.startActivity(
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + context.packageName)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        )
    }
}
