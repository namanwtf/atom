package atom.voice.live

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.transformLatest

/**
 * Ends a Live session nobody is using. A session left on (the phone put down, the user walked away) otherwise keeps
 * the microphone, the connection and the screen pictures going until its 10-minute limit. Quiet means: no words from
 * the user or from ATOM, ATOM not speaking and no phone action under way, for [QUIET_MS]. The microphone level does
 * not count, so background noise does not keep a session alive.
 */
internal object LiveIdle {
    const val QUIET_MS = 2 * 60_000L

    /** What counts as something happening; equal values in a row mean nothing happened. */
    data class Activity(val heard: String, val said: String, val doing: String?, val speaking: Boolean, val muted: Boolean) {
        val busy: Boolean get() = doing != null || speaking
    }

    fun activity(on: LiveState.On) = Activity(on.heard, on.said, on.doing, on.speaking, on.muted)

    /** Returns once the session has been quiet for [quietMs]; never while it is busy or not on. */
    @OptIn(ExperimentalCoroutinesApi::class)
    suspend fun awaitQuiet(states: Flow<LiveState>, quietMs: Long = QUIET_MS) {
        states.map { (it as? LiveState.On)?.let(::activity) }
            .distinctUntilChanged()
            .transformLatest { a ->
                if (a != null && !a.busy) {
                    delay(quietMs)
                    emit(Unit)
                }
            }
            .first()
    }
}
