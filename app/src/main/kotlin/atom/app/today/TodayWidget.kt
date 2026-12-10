package atom.app.today

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.View
import android.widget.RemoteViews
import atom.app.R
import atom.app.ui.MainActivity
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * "ATOM Today" on the home screen: the top three items and an Ask ATOM button. It has no timer of its own
 * (updatePeriodMillis is 0); [TodayWidgets] redraws it when a chat notification arrives (at most once a minute),
 * when ATOM is opened and when the day changes.
 */
class TodayWidgetProvider : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        val pending = goAsync()
        TodayWidgets.redraw(context) { pending.finish() }
    }

    override fun onEnabled(context: Context) {
        TodayPrefs(context).widgetsOn = true
        TodayAlarms.sync(context)
    }

    override fun onDisabled(context: Context) {
        TodayPrefs(context).widgetsOn = false
        TodayAlarms.sync(context)
    }
}

object TodayWidgets {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val main by lazy { Handler(Looper.getMainLooper()) }
    private val queued = AtomicBoolean(false)

    @Volatile
    private var lastRedraw = 0L

    private const val SETTLE_MS = 2_000L
    private const val REQ_OPEN = 0x7D01
    private const val REQ_ASK = 0x7D02

    fun ids(context: Context): IntArray = runCatching {
        AppWidgetManager.getInstance(context).getAppWidgetIds(ComponentName(context, TodayWidgetProvider::class.java))
    }.getOrDefault(IntArray(0))

    /**
     * A notification was recorded: redraw when it is a chat and a widget exists, at most once a minute. Called on
     * the main thread by the notification listener; returns at once.
     */
    fun onNotification(context: Context, packageName: String, category: String?, conversation: String?) {
        if (!TodayBuilder.isChat(packageName, category, conversation)) return
        if (!TodayPrefs(context).widgetsOn) return
        val app = context.applicationContext
        // A short settle time lets the history writer store this notification first; one delayed redraw then covers
        // every chat that arrives within the minute. No wakelock: if the phone sleeps first, it runs when the process
        // next gets the CPU.
        val wait = maxOf(WidgetThrottle.delay(SystemClock.elapsedRealtime(), lastRedraw), SETTLE_MS)
        if (queued.compareAndSet(false, true)) {
            main.postDelayed({
                queued.set(false)
                redraw(app)
            }, wait)
        }
    }

    /** ATOM was opened, or the day changed: redraw now if a widget exists. */
    fun refresh(context: Context) {
        val prefs = TodayPrefs(context)
        val present = ids(context).isNotEmpty()
        // Keeps the flag right after a restore or cleared data, when the widget's enable call never came.
        if (present != prefs.widgetsOn) prefs.widgetsOn = present
        if (present) redraw(context.applicationContext)
    }

    /** Reads the data off the main thread and pushes new views to every widget. */
    fun redraw(context: Context, done: () -> Unit = {}) {
        val app = context.applicationContext
        lastRedraw = SystemClock.elapsedRealtime()
        scope.launch {
            try {
                val ids = ids(app)
                if (ids.isNotEmpty()) {
                    val (inputs, model) = TodaySource.model(app)
                    val rows = TodayRows.top(model, inputs.now, inputs.zone, TodaySource.use24h(app), story = DayStories.cached(app))
                    val views = views(app, rows, TodayFormat.day(inputs.now, inputs.zone))
                    runCatching { AppWidgetManager.getInstance(app).updateAppWidget(ids, views) }
                }
            } finally {
                done()
            }
        }
    }

    /** The widget's views for [rows]; also used by the debug preview. */
    fun views(context: Context, rows: List<WidgetRow>, date: String): RemoteViews {
        val v = RemoteViews(context.packageName, R.layout.today_widget)
        v.setTextViewText(R.id.today_widget_date, date)
        val slots = listOf(
            Triple(R.id.today_widget_row1, R.id.today_widget_row1_title, R.id.today_widget_row1_detail),
            Triple(R.id.today_widget_row2, R.id.today_widget_row2_title, R.id.today_widget_row2_detail),
            Triple(R.id.today_widget_row3, R.id.today_widget_row3_title, R.id.today_widget_row3_detail),
        )
        val open = PendingIntent.getActivity(
            context, REQ_OPEN, MainActivity.routeIntent(context, TodayRoutes.TODAY),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        slots.forEachIndexed { i, (row, title, detail) ->
            val item = rows.getOrNull(i)
            v.setViewVisibility(row, if (item == null) View.GONE else View.VISIBLE)
            if (item != null) {
                v.setTextViewText(title, item.title)
                v.setTextViewText(detail, item.detail)
                v.setOnClickPendingIntent(row, open)
            }
        }
        v.setViewVisibility(R.id.today_widget_empty, if (rows.isEmpty()) View.VISIBLE else View.GONE)
        v.setOnClickPendingIntent(R.id.today_widget_header, open)
        v.setOnClickPendingIntent(R.id.today_widget_empty, open)
        val ask = PendingIntent.getActivity(
            context, REQ_ASK, MainActivity.composeIntent(context),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        v.setOnClickPendingIntent(R.id.today_widget_ask, ask)
        return v
    }
}

/** Routes of the Today feature. */
object TodayRoutes {
    const val TODAY = "today"
}
