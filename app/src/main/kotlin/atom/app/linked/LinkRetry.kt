package atom.app.linked

/**
 * When the phone tries again to reach a linked computer that did not answer. With the screen on: after [gap], which
 * grows from 15 s to [LinkedService.MAX_GAP_MS]. With the screen off: no timed try at all (null), only when the
 * network changes or the screen comes on. A computer left off overnight otherwise cost a connection try and a
 * network search every 5 minutes all night, inside a service the phone counts as in use.
 */
object LinkRetry {
    /** How long to wait before the next try, or null to wait for the network or the screen only. */
    fun waitMs(gap: Long, screenOn: Boolean): Long? = if (screenOn) gap else null

    /** The gap after [gap]: twice as long, at most [LinkedService.MAX_GAP_MS]. */
    fun next(gap: Long): Long = (gap * 2).coerceAtMost(LinkedService.MAX_GAP_MS)
}
