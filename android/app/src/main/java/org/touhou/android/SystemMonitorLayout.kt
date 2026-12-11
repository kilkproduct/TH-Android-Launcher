package org.touhou.android

/**
 * Where the floating system monitor sits, how big it is, and how far a drag moves it.
 *
 * The overlay used to be a fixed-size window pinned at (20, 100) with no touch
 * handling at all: it could not be moved, could not be resized, and forgot where it
 * was every time the launcher restarted. Keeping the arithmetic here means the
 * parts that can be wrong -- the bounds, the drag maths, the scaling -- are covered
 * by a JVM test rather than by tilting a phone.
 */
internal object SystemMonitorLayout {

    /** Smallest useful size; below this the labels stop fitting. */
    const val MIN_SCALE = 0.7f

    /** Largest size before the overlay covers the play field. */
    const val MAX_SCALE = 2.0f

    /** Size the overlay is drawn at before any scaling. */
    const val DEFAULT_SCALE = 1.0f

    /**
     * Unscaled width of the overlay, in dp.
     *
     * Wide enough for the longest label/value pair it draws ("Sys RAM  3.4/7.6 GB",
     * "Battery  78% 31.2°C"), because a value that has to be cut is a value the player
     * cannot read.
     */
    const val BASE_WIDTH_DP = 212f

    /**
     * Unscaled height of the overlay, in dp: header, seven rows, and the padding.
     *
     * Seven is every row the monitor can draw (CPU, app and system RAM, GL version,
     * battery, thermal state, refresh rate). Which of them a device produces varies --
     * thermal state needs API 29, the CPU delta needs a second sample -- so the box is
     * sized for the most, not the average.
     */
    const val BASE_HEIGHT_DP = 200f

    /** Default window offset, so a fresh install does not land under the status bar. */
    const val DEFAULT_X = 20
    const val DEFAULT_Y = 100

    /** Keeps a pinch (or a stored value) inside the useful range. */
    fun clampScale(scale: Float): Float {
        if (scale.isNaN()) return DEFAULT_SCALE
        return scale.coerceIn(MIN_SCALE, MAX_SCALE)
    }

    fun scaledWidthDp(scale: Float): Float = BASE_WIDTH_DP * clampScale(scale)

    fun scaledHeightDp(scale: Float): Float = BASE_HEIGHT_DP * clampScale(scale)

    /** A drag in window coordinates: the window follows the finger one for one. */
    fun draggedTo(startX: Int, startY: Int, dx: Float, dy: Float): Pair<Int, Int> {
        if (dx.isNaN() || dy.isNaN()) return startX to startY
        return (startX + dx.toInt()) to (startY + dy.toInt())
    }

    /** A pinch starting from [startScale] with spans [startSpan] and [currentSpan]. */
    fun pinchedScale(startScale: Float, startSpan: Float, currentSpan: Float): Float {
        if (startSpan <= 0f || currentSpan <= 0f) return clampScale(startScale)
        return clampScale(startScale * (currentSpan / startSpan))
    }
}
