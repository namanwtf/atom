package atom.app.link

import atom.app.ondevice.OnDevicePack
import atom.app.ondevice.PackState
import atom.app.ondevice.TextReading
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/**
 * The "Read text in Engram's pictures" line under a connected Engram: one button that gets everything ATOM needs to
 * answer Engram's `ai.read_text` (the text-reading files and, if missing, the on-device AI pack they run on), so the
 * user never has to find two settings in two places. What the line says is worked out here, apart from the screen,
 * so it can be tested.
 */
internal object EngramReading {
    enum class Button { TurnOn, TryAgain }

    sealed interface View {
        val button: Button?

        /** Not on yet. [mb] is what the one tap downloads, or null when the pack's size is not known yet. */
        data class Offer(val mb: Int?) : View {
            override val button get() = Button.TurnOn
        }

        data class Getting(val percent: Int) : View {
            override val button get() = null
        }

        data object Ready : View {
            override val button get() = null
        }

        data class Failed(val reason: String) : View {
            override val button get() = Button.TryAgain
        }
    }

    /**
     * What the line shows. [filesBytes] is the size of the text-reading files; [packBytes] the published size of this
     * version's pack, or null when not known.
     */
    fun view(reading: TextReading.State, pack: PackState, packReady: Boolean, filesBytes: Long, packBytes: Long?): View =
        when (reading) {
            TextReading.State.Ready -> View.Ready
            is TextReading.State.Downloading -> View.Getting(percent(reading.done, reading.total))
            is TextReading.State.Failed -> View.Failed(reading.reason)
            TextReading.State.Off -> View.Offer(mb(filesBytes, if (packReady) 0L else packBytes))
            TextReading.State.NeedsPack -> when (pack) {
                is PackState.Downloading -> View.Getting(pack.percent)
                PackState.Verifying -> View.Getting(100)
                PackState.Checking -> View.Getting(0)
                is PackState.Failed -> View.Failed(pack.reason)
                // Missing, outdated, or ready a moment before reading notices: the one tap gets the pack.
                else -> View.Offer(mb(0L, if (packReady) 0L else packBytes))
            }
        }

    /**
     * The one tap: switches reading on and, when the pack is not there, gets it too. [scope] should be the app's, so
     * leaving the screen does not stop the download.
     */
    fun turnOn(scope: CoroutineScope) {
        TextReading.enable()
        if (!OnDevicePack.ready.value) {
            val outdated = OnDevicePack.state.value is PackState.Outdated
            scope.launch { OnDevicePack.download(keepOutdated = outdated) }
        }
    }

    private fun percent(done: Long, total: Long): Int =
        if (total <= 0) 0 else ((done * 100) / total).toInt().coerceIn(0, 100)

    private fun mb(files: Long, pack: Long?): Int? {
        if (pack == null || files + pack <= 0) return null
        return ((files + pack + 999_999) / 1_000_000).toInt()
    }
}
