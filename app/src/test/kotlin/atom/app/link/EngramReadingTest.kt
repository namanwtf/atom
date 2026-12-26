package atom.app.link

import atom.app.link.EngramReading.Button
import atom.app.link.EngramReading.View
import atom.app.ondevice.PackState
import atom.app.ondevice.TextReading
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class EngramReadingTest {
    private val files = 34_000_000L
    private val pack = 60_500_000L

    private fun view(reading: TextReading.State, packState: PackState = PackState.Missing, packReady: Boolean = false, packBytes: Long? = pack) =
        EngramReading.view(reading, packState, packReady, files, packBytes)

    @Test fun offTheOneTapCountsEverythingItDownloads() {
        assertEquals(View.Offer(95), view(TextReading.State.Off))
        assertEquals(Button.TurnOn, view(TextReading.State.Off).button)
        // The pack is already there: only the reading files.
        assertEquals(View.Offer(34), view(TextReading.State.Off, PackState.Ready(pack), packReady = true))
        // The pack's size is not known yet: no number rather than a wrong one.
        assertEquals(View.Offer(null), view(TextReading.State.Off, packBytes = null))
    }

    @Test fun waitingForThePackOffersToGetIt() {
        assertEquals(View.Offer(61), view(TextReading.State.NeedsPack, PackState.Missing))
        assertEquals(View.Offer(61), view(TextReading.State.NeedsPack, PackState.Outdated(1)))
        assertEquals(Button.TurnOn, view(TextReading.State.NeedsPack, PackState.Missing).button)
    }

    @Test fun progressCoversTheFilesAndThenThePack() {
        assertEquals(View.Getting(50), view(TextReading.State.Downloading(17_000_000, files)))
        assertEquals(View.Getting(0), view(TextReading.State.Downloading(0, 0)))
        assertEquals(View.Getting(25), view(TextReading.State.NeedsPack, PackState.Downloading(25, 100)))
        assertEquals(View.Getting(100), view(TextReading.State.NeedsPack, PackState.Verifying))
        assertEquals(View.Getting(0), view(TextReading.State.NeedsPack, PackState.Checking))
        assertNull(view(TextReading.State.NeedsPack, PackState.Verifying).button)
    }

    @Test fun readyHasNoButtonAndAFailureCanBeTriedAgain() {
        assertEquals(View.Ready, view(TextReading.State.Ready, PackState.Ready(pack), packReady = true))
        assertNull(View.Ready.button)
        assertEquals(View.Failed("download interrupted"), view(TextReading.State.NeedsPack, PackState.Failed("download interrupted")))
        assertEquals(View.Failed("no network"), view(TextReading.State.Failed("no network")))
        assertEquals(Button.TryAgain, view(TextReading.State.Failed("no network")).button)
    }
}
