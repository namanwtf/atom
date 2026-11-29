package atom.app.ui.chat

/** The composer's context gauge ([ContextInfo]) as numbers: how much of the circle is filled, and its colour level. */
internal object ContextGauge {
    enum class Level { Normal, High, Full }

    /** The wedge starts at the top of the circle and fills clockwise. */
    const val START_ANGLE = -90f

    /** Degrees filled for [fraction] of the window used; never more than the whole circle. */
    fun sweep(fraction: Float): Float = 360f * fraction.coerceIn(0f, 1f)

    /** Amber from 75%, red from 92%. */
    fun level(fraction: Float): Level = when {
        fraction >= 0.92f -> Level.Full
        fraction >= 0.75f -> Level.High
        else -> Level.Normal
    }
}
