package atom.overlay.run

import atom.ui.feature.RunPhase

/**
 * When the "Result ready" card shows. It is for a run that drove the screen and finished while the user was
 * elsewhere. Inside ATOM the chat already shows the answer, and the card would cover the bottom of the app (the
 * composer, lists) for its 30 s, so it does not show there and goes away when ATOM comes to the front.
 */
object ResultCard {
    fun shows(drove: Boolean, presentedElsewhere: Boolean, phase: RunPhase, appInFront: Boolean): Boolean =
        drove && !presentedElsewhere && phase != RunPhase.Cancelled && !appInFront

    /** An open card closes when one of ATOM's own screens starts. */
    fun closesOnAppOpened(cardShown: Boolean): Boolean = cardShown
}
