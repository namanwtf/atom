package atom.app.ui.chat

/**
 * The first thing a new user meets. On a fresh install nothing can answer yet (the default online AI has no key), so
 * instead of a model picker hidden behind the capsule the empty home shows one card with the two ways to give ATOM
 * a brain, in plain words: free on this phone, or an online AI. Everything else on the home waits until one works,
 * so there is only one thing to do. Pure, so it is unit-tested.
 */
internal object StartChoice {
    /** True while the home should show the "how ATOM thinks" card: nothing chosen can answer, and Live is not on. */
    fun show(status: ModelStatus, live: Boolean): Boolean = !live && !status.ready

    /** The suggestion chips and setup nudges wait for a working brain: tapping them before that only shows an error. */
    fun showSuggestions(status: ModelStatus, live: Boolean): Boolean = !show(status, live)
}
