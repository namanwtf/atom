package atom.app.agent

/**
 * When the steps of a learned routine ([LearnedSteps]) are run again without the model ([atom.core.agent.Replay])
 * rather than only given as a hint: the request must be nearly the same as the one that taught them, and the routine
 * must not have failed since. A hint can be loose because the model checks every step; a replay acts first, so it
 * waits for a close match. Pure, so it is unit-tested.
 */
internal object LearnedReplay {
    /** Share of words two requests must have in common for a replay (a hint needs far less). */
    const val MIN_SIMILARITY = 0.65

    fun closeEnough(request: String, r: LearnedSteps.Routine): Boolean {
        if (r.misses > 0) return false
        val a = LearnedSteps.words(request).toSet()
        val b = r.words.toSet()
        if (a.isEmpty() || b.isEmpty()) return false
        return (a intersect b).size.toDouble() / (a union b).size >= MIN_SIMILARITY
    }
}
