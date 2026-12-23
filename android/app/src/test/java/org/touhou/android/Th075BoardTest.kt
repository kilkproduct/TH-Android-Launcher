package org.touhou.android

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pins TH07.5's own board: the fighter controls the reference overlays draw, pressing
 * exactly the keys the engine reads, with the pad movable like any other button.
 *
 * The shared board's Shoot/Focus/Bomb/Auto say nothing in Immaterial and Missing
 * Power, so these tests pin the replacement set instead: upstream's keyboard map
 * (Z X C S), IaMP's own action names (A = weak, D = dash), Escape to pause and
 * Return as the start edge.
 */
class Th075BoardTest {

    private val shapes = listOf(
        2412f to 1080f, 1920f to 1080f, 1200f to 900f, 1080f to 1080f, 1080f to 2412f,
    )

    private fun th075(name: String): TouchBoard.Control = TouchBoard.th075Control(name)

    private fun diameter(r: FloatArray): Float = minOf(r[2] - r[0], r[3] - r[1])

    @Test
    fun `every button presses the key its label promises`() {
        // Upstream's map: Z weak attack (also menu confirm), X strong attack (also
        // menu cancel), C spell card, S dash, Escape pause, Return start. A and D
        // are IaMP's own names for the weak and dash actions, so they press the
        // same keys as Z and S.
        assertEquals(listOf(SdlKey.KEYCODE_Z), TouchBoard.keysFor(th075("Z")))
        assertEquals(listOf(SdlKey.KEYCODE_X), TouchBoard.keysFor(th075("X")))
        assertEquals(listOf(SdlKey.KEYCODE_C), TouchBoard.keysFor(th075("C")))
        assertEquals(listOf(SdlKey.KEYCODE_S), TouchBoard.keysFor(th075("S")))
        assertEquals(listOf(SdlKey.KEYCODE_Z), TouchBoard.keysFor(th075("A")))
        assertEquals(listOf(SdlKey.KEYCODE_S), TouchBoard.keysFor(th075("D")))
        assertEquals(listOf(SdlKey.KEYCODE_ESCAPE), TouchBoard.keysFor(th075("ESC")))
        assertEquals(listOf(SdlKey.KEYCODE_ENTER), TouchBoard.keysFor(th075("Q")))
        // Labels promise the action, not the key cap: pause reads II like every
        // other game's pause button, Return reads Start, and the duplicated
        // arcade buttons say so twice.
        assertEquals("Weak", th075("A").label)
        assertEquals("Weak", th075("Z").label)
        assertEquals("Strong", th075("X").label)
        assertEquals("Spell", th075("C").label)
        assertEquals("Dash", th075("D").label)
        assertEquals("Dash", th075("S").label)
        assertEquals("II", th075("ESC").label)
        assertEquals("Start", th075("Q").label)
    }

    @Test
    fun `Q presses the documented enter key code`() {
        assertEquals(66, SdlKey.KEYCODE_ENTER.androidKeyCode)
    }

    @Test
    fun `the board is six buttons, two corner keys and the pad`() {
        val shown = TouchBoard.activeControls(controlMethod = TouchBoard.CONTROL_METHOD_TH075)
        assertEquals(
            listOf("D", "A", "S", "Z", "X", "C", "ESC", "Q", "DPAD"),
            shown.map { it.name },
        )
        // None of the danmaku board leaks in: there is no latch here to trip by
        // accident, and no second pause button under another name.
        assertTrue(shown.none { it.name in listOf("SHOOT", "FOCUS", "BOMB", "AUTO", "PAUSE") })
    }

    @Test
    fun `the six action buttons are one size and never overlap`() {
        val actions = listOf("D", "A", "S", "Z", "X", "C")
        for ((w, h) in shapes) {
            for (scale in listOf(0.5f, 1f, 1.5f, 2f)) {
                val rects = TouchBoard.th075Controls.map {
                    it.name to TouchBoard.rect(it, w, h, TouchBoard.Handedness.LEFT, scale)
                }
                val byName = rects.toMap()
                val first = diameter(byName.getValue("Z"))
                for (name in actions) {
                    assertEquals(
                        "$name must be Z-sized on ${w}x$h at ${scale}x",
                        first.toDouble(), diameter(byName.getValue(name)).toDouble(), 0.01,
                    )
                }
                for (i in rects.indices) {
                    val (name, r) = rects[i]
                    assertTrue(
                        "$name leaves the board on ${w}x$h at ${scale}x",
                        r[0] >= 0f && r[1] >= 0f && r[2] <= w && r[3] <= h,
                    )
                    for (j in i + 1 until rects.size) {
                        val (otherName, other) = rects[j]
                        val overlaps = r[0] < other[2] && other[0] < r[2] &&
                            r[1] < other[3] && other[1] < r[3]
                        assertFalse(
                            "$name overlaps $otherName on ${w}x$h at ${scale}x", overlaps,
                        )
                    }
                }
            }
        }
    }

    @Test
    fun `the pad sits bottom-left and moves with the layout`() {
        val w = 2412f
        val h = 1080f
        val r = TouchBoard.rect(th075("DPAD"), w, h, TouchBoard.Handedness.RIGHT)
        assertTrue("the pad must hug the left edge", r[0] < w * 0.05f)
        assertTrue("the pad must hug the bottom", r[3] > h * 0.95f)
        assertEquals(
            "the pad is square", (r[2] - r[0]).toDouble(), (r[3] - r[1]).toDouble(), 0.01,
        )
        // The buttons hug the opposite corner, two rows of three.
        val s = TouchBoard.rect(th075("S"), w, h, TouchBoard.Handedness.RIGHT)
        assertTrue("the buttons must hug the right edge", s[2] > w * 0.95f)
        assertTrue("the buttons must hug the bottom", s[3] < h * 0.9f)
        val z = TouchBoard.rect(th075("Z"), w, h, TouchBoard.Handedness.RIGHT)
        assertTrue("Z is below D, in the second row", z[1] > s[1] && z[0] < s[0])

        // The editor's placement moves the pad like any other button, which is what
        // makes it adjustable there.
        val moved = TouchBoard.rect(
            th075("DPAD"), w, h, TouchBoard.Handedness.RIGHT,
            layout = TouchLayout.DEFAULT.with(
                "DPAD", TouchLayout.Placement(dx = 0.05f, dy = -0.05f),
            ),
        )
        assertTrue("the pad moved right", moved[0] > r[0] + w * 0.03f)
        assertTrue("the pad moved up", moved[3] < r[3] - h * 0.03f)
    }

    @Test
    fun `the corner keys sit small in the top-right`() {
        val w = 2412f
        val h = 1080f
        val esc = TouchBoard.rect(th075("ESC"), w, h, TouchBoard.Handedness.RIGHT)
        val q = TouchBoard.rect(th075("Q"), w, h, TouchBoard.Handedness.RIGHT)
        assertTrue("ESC must sit in the top band", esc[1] < h * 0.2f)
        assertTrue("Q must sit in the top band", q[1] < h * 0.2f)
        assertTrue("Q is outermost, at the right edge", q[2] > w * 0.95f)
        assertTrue("ESC sits beside Q", esc[2] <= q[0])
        assertTrue(
            "both are pressable",
            diameter(esc) >= 64f && diameter(q) >= 64f,
        )
    }

    @Test
    fun `the pad and buttons follow the handedness setting`() {
        val w = 2412f
        val h = 1080f
        // Buttons right (the default): pad bottom-left, buttons bottom-right.
        val padDefault = TouchBoard.rect(th075("DPAD"), w, h, TouchBoard.Handedness.RIGHT)
        assertTrue("pad hugs left for right-side buttons", padDefault[0] < w * 0.05f)
        val buttonsDefault = TouchBoard.rect(th075("C"), w, h, TouchBoard.Handedness.RIGHT)
        assertTrue("buttons hug right", buttonsDefault[2] > w * 0.95f)
        // Buttons left: the whole board mirrors -- the setting taking effect,
        // which is what the editor preview and the game both draw.
        val padLeft = TouchBoard.rect(th075("DPAD"), w, h, TouchBoard.Handedness.LEFT)
        assertTrue("pad hugs right for left-side buttons", padLeft[2] > w * 0.95f)
        val buttonsLeft = TouchBoard.rect(th075("Z"), w, h, TouchBoard.Handedness.LEFT)
        assertTrue("buttons hug left", buttonsLeft[0] < w * 0.05f)
        // A pinned pad side wins over handedness, like the shared board.
        val pinned = TouchBoard.rect(
            th075("DPAD"), w, h, TouchBoard.Handedness.RIGHT,
            arrowPad = TouchBoard.Handedness.RIGHT,
        )
        assertTrue("a pinned pad side wins", pinned[2] > w * 0.95f)
    }

    @Test
    fun `no touch steers the analog stick on this board`() {
        // The pad is the stick. An off-pad touch is a button or nothing, and an
        // analog vector under a fighter's directions would walk the wrong way.
        val w = 2412f
        val h = 1080f
        for ((x, y) in listOf(
            0f to 0f, w / 2f to h / 2f, w * 0.6f to h * 0.4f, w - 10f to h - 10f,
        )) {
            assertFalse(
                "steersAt must be false at ($x, $y)",
                TouchBoard.steersAt(
                    x, y, w, h, TouchBoard.Handedness.LEFT, emptySet(),
                    controlMethod = TouchBoard.CONTROL_METHOD_TH075,
                ),
            )
        }
    }

    @Test
    fun `held buttons press only their own keys`() {
        assertEquals(
            setOf(SdlKey.KEYCODE_Z, SdlKey.KEYCODE_C),
            TouchBoard.wantedKeys(
                setOf(th075("Z"), th075("C")), autoShoot = false, focusLatched = false,
            ),
        )
        assertEquals(
            setOf(SdlKey.KEYCODE_ENTER),
            TouchBoard.wantedKeys(
                setOf(th075("Q")), autoShoot = false, focusLatched = false,
            ),
        )
    }

    @Test
    fun `the pad reports directions from its own square`() {
        val w = 2412f
        val h = 1080f
        val r = TouchBoard.rect(th075("DPAD"), w, h, TouchBoard.Handedness.LEFT)
        val cx = (r[0] + r[2]) / 2f
        val cy = (r[1] + r[3]) / 2f
        val reach = (r[2] - r[0]) * 0.4f
        assertEquals(TouchBoard.Direction.RIGHT, TouchBoard.dpadDirectionOf(cx, cy, cx + reach, cy, w))
        assertEquals(
            TouchBoard.Direction.UP_LEFT,
            TouchBoard.dpadDirectionOf(cx, cy, cx - reach, cy - reach, w),
        )
        assertEquals(TouchBoard.Direction.NONE, TouchBoard.dpadDirectionOf(cx, cy, cx, cy, w))
    }

    @Test
    fun `a hidden TH075 button leaves the board`() {
        val layout = TouchLayout.DEFAULT.with("C", TouchLayout.Placement(visible = false))
        val shown = TouchBoard.activeControls(
            controlMethod = TouchBoard.CONTROL_METHOD_TH075, layout = layout,
        ).map { it.name }
        assertFalse("C must not be drawn or hit", shown.contains("C"))
        assertTrue(shown.contains("Z"))
        // The pad can be put away too, like any other control.
        val noPad = TouchLayout.DEFAULT.with("DPAD", TouchLayout.Placement(visible = false))
        val shownNoPad = TouchBoard.activeControls(
            controlMethod = TouchBoard.CONTROL_METHOD_TH075, layout = noPad,
        ).map { it.name }
        assertFalse(shownNoPad.contains("DPAD"))
    }
}
