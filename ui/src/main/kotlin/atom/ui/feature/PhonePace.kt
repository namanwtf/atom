package atom.ui.feature

/**
 * How fast ATOM works the phone. A spoken request (voice chat, Live) has the user waiting in real time, so while
 * one drives the phone the screen tools wait less for the screen to settle, the tap pointer barely pauses, and each
 * action returns the screen as it is after it, so the model needs no separate read_screen. Safety checks (app rules,
 * the ask before paying, deleting or posting) are the same.
 */
object PhonePace {
    @Volatile
    private var quickRun: String? = null

    /** True while a spoken request drives the phone. */
    val quick: Boolean get() = quickRun != null

    /** Run [runId] (a spoken request) starts driving the phone quickly. */
    fun startQuick(runId: String) {
        quickRun = runId
    }

    /** Run [runId] ended; the pace goes back to normal unless another quick run took over. */
    fun end(runId: String) {
        if (quickRun == runId) quickRun = null
    }
}
