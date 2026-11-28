package atom.overlay

import atom.overlay.run.ResultCard
import atom.ui.feature.RunPhase
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ResultCardTest {
    @Test
    fun showsForAScreenRunThatEndedWhileTheUserWasElsewhere() {
        assertTrue(ResultCard.shows(drove = true, presentedElsewhere = false, phase = RunPhase.Done, appInFront = false))
        assertTrue(ResultCard.shows(drove = true, presentedElsewhere = false, phase = RunPhase.Failed, appInFront = false))
    }

    @Test
    fun neverOverAtomItself() {
        // The chat shows the answer; the card would cover the composer and lists for 30 s.
        assertFalse(ResultCard.shows(drove = true, presentedElsewhere = false, phase = RunPhase.Done, appInFront = true))
        assertFalse(ResultCard.shows(drove = true, presentedElsewhere = false, phase = RunPhase.Failed, appInFront = true))
    }

    @Test
    fun notForStoppedRunsOtherPresentersOrRunsThatDidNotDriveTheScreen() {
        assertFalse(ResultCard.shows(drove = true, presentedElsewhere = false, phase = RunPhase.Cancelled, appInFront = false))
        assertFalse(ResultCard.shows(drove = true, presentedElsewhere = true, phase = RunPhase.Done, appInFront = false))
        assertFalse(ResultCard.shows(drove = false, presentedElsewhere = false, phase = RunPhase.Done, appInFront = false))
    }

    @Test
    fun anOpenCardClosesWhenAtomOpens() {
        assertTrue(ResultCard.closesOnAppOpened(cardShown = true))
        assertFalse(ResultCard.closesOnAppOpened(cardShown = false))
    }
}
