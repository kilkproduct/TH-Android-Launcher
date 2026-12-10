package org.touhou.android

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The floating monitor's geometry: how big it may get, and how a drag moves it.
 *
 * The overlay used to have none of this. It was a fixed-size window pinned at one
 * corner, with no touch handling, so it could not be moved or resized and it
 * reopened at the same spot every time. Everything a gesture changes now goes
 * through these functions, so they are worth pinning down.
 */
class SystemMonitorLayoutTest {

    @Test
    fun `the scale cannot leave the usable range`() {
        assertEquals(SystemMonitorLayout.MIN_SCALE, SystemMonitorLayout.clampScale(0.1f), 0.0001f)
        assertEquals(SystemMonitorLayout.MAX_SCALE, SystemMonitorLayout.clampScale(9f), 0.0001f)
        assertEquals(1.4f, SystemMonitorLayout.clampScale(1.4f), 0.0001f)
    }

    @Test
    fun `a broken scale falls back to the default instead of drawing nothing`() {
        assertEquals(SystemMonitorLayout.DEFAULT_SCALE, SystemMonitorLayout.clampScale(Float.NaN), 0.0001f)
    }

    @Test
    fun `a bigger scale is a bigger window`() {
        val small = SystemMonitorLayout.scaledWidthDp(SystemMonitorLayout.MIN_SCALE)
        val normal = SystemMonitorLayout.scaledWidthDp(1f)
        val large = SystemMonitorLayout.scaledWidthDp(SystemMonitorLayout.MAX_SCALE)

        assertTrue("width must grow with the scale", small < normal && normal < large)
        assertTrue(
            "height must grow with the scale",
            SystemMonitorLayout.scaledHeightDp(SystemMonitorLayout.MIN_SCALE) <
                SystemMonitorLayout.scaledHeightDp(SystemMonitorLayout.MAX_SCALE),
        )
        assertEquals(SystemMonitorLayout.BASE_WIDTH_DP, normal, 0.0001f)
        assertEquals(SystemMonitorLayout.BASE_HEIGHT_DP, SystemMonitorLayout.scaledHeightDp(1f), 0.0001f)
    }

    @Test
    fun `a drag moves the window by exactly what the finger moved`() {
        assertEquals(120 to 260, SystemMonitorLayout.draggedTo(20, 100, 100f, 160f))
        assertEquals(0 to 60, SystemMonitorLayout.draggedTo(20, 100, -20f, -40f))
        // Sub-pixel jitter is not a movement.
        assertEquals(20 to 100, SystemMonitorLayout.draggedTo(20, 100, 0.4f, 0.6f))
    }

    @Test
    fun `a broken drag leaves the window where it was`() {
        assertEquals(20 to 100, SystemMonitorLayout.draggedTo(20, 100, Float.NaN, 12f))
    }

    @Test
    fun `pinching scales around the start of the gesture`() {
        assertEquals(1.5f, SystemMonitorLayout.pinchedScale(1f, 100f, 150f), 0.0001f)
        assertEquals(0.75f, SystemMonitorLayout.pinchedScale(1f, 200f, 150f), 0.0001f)
        // A pinch cannot leave the range, however far apart the fingers go.
        assertEquals(SystemMonitorLayout.MAX_SCALE, SystemMonitorLayout.pinchedScale(1.9f, 100f, 400f), 0.0001f)
        assertEquals(SystemMonitorLayout.MIN_SCALE, SystemMonitorLayout.pinchedScale(0.8f, 400f, 20f), 0.0001f)
    }

    @Test
    fun `a pinch with no span is ignored rather than dividing by zero`() {
        assertEquals(1.2f, SystemMonitorLayout.pinchedScale(1.2f, 0f, 100f), 0.0001f)
        assertEquals(1.2f, SystemMonitorLayout.pinchedScale(1.2f, 100f, 0f), 0.0001f)
    }
}
