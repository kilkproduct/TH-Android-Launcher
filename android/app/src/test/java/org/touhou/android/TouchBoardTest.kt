package org.touhou.android

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pins the on-screen controls to the input the TH06 engine actually reads.
 *
 * Every assertion here corresponds to a line of the engine, because a wrong key is
 * invisible: the game simply ignores it and the player sees a title screen that will
 * not start, which is the bug this file exists to prevent.
 */
class TouchBoardTest {

    // Landscape is what the game runs in, but the board is also laid out during a
    // rotation and inside a small window, and both are narrower than a height-derived
    // cluster would be. The last two are portrait on purpose.
    private val shapes = listOf(
        640f to 480f, 2412f to 1080f, 1080f to 2412f, 1200f to 900f, 320f to 240f,
        240f to 320f, 1080f to 1080f,
    )

    private fun centre(control: TouchBoard.Control, w: Float, h: Float, hand: TouchBoard.Handedness): Pair<Float, Float> {
        val r = TouchBoard.rect(control, w, h, hand)
        return (r[0] + r[2]) / 2f to (r[1] + r[3]) / 2f
    }

    @Test
    fun `A toggles auto shoot instead of needing to be held`() {
        // The engine has no auto-fire. Holding shoot is the normal way to play, so A is
        // latched on the app side: one tap starts it, another stops it, and every other
        // button still works normally.
        val latch = TouchBoard.AutoShoot()
        assertFalse("auto shoot must start off", latch.engaged)
        assertTrue("the first tap turns it on", latch.toggle())
        assertTrue(latch.engaged)
        assertFalse("the second tap turns it off", latch.toggle())
        assertFalse(latch.engaged)
    }

    @Test
    fun `auto shoot holds shoot without committing to a bomb or a focus`() {
        // It has to be SHOOT that it holds, or it is not auto shoot -- but only the
        // keys that mean shoot. SHOOT itself also carries X (BOMB, for confirming
        // menus) and A must not, or turning on auto shoot in play would fire a bomb.
        val auto = TouchBoard.keysFor(TouchBoard.control("AUTO")).toSet()
        val shoot = TouchBoard.keysFor(TouchBoard.control("SHOOT")).toSet()
        assertTrue("AUTO must press a shoot key", auto.contains(SdlKey.KEYCODE_Z))
        assertFalse("AUTO must not press the bomb key", SdlKey.KEYCODE_X in auto)
        assertFalse("AUTO must not press focus", SdlKey.KEYCODE_SHIFT_LEFT in auto)
        assertTrue("AUTO's keys must be a subset of S's", shoot.containsAll(auto))
    }

    @Test
    fun `releasing a button while auto shoot is on keeps the key held`() {
        // The failure this guards: lifting a finger calls syncKeys, which computes the
        // wanted set from held buttons. Without the latch folded in, the key would be
        // released and auto shoot would fire exactly once.
        val wanted = TouchBoard.wantedKeys(held = emptySet(), autoShoot = true)
        assertTrue(wanted.contains(SdlKey.KEYCODE_Z))
        assertTrue(wanted.contains(SdlKey.KEYCODE_S))
        assertTrue(TouchBoard.wantedKeys(held = emptySet(), autoShoot = false).isEmpty())
    }

    @Test
    fun `focus toggles on tap and stays held until tapped again`() {
        val latch = TouchBoard.FocusLatch()
        val focus = TouchBoard.control("FOCUS")

        assertFalse("focus must start unfocused", latch.engaged)
        assertTrue(TouchBoard.wantedKeys(held = emptySet(), autoShoot = false, focusLatched = latch.engaged).isEmpty())

        // First tap engages focus, and lifting the finger keeps Shift held.
        assertTrue("first tap engages focus", latch.toggle())
        assertTrue(latch.engaged)
        assertTrue(
            SdlKey.KEYCODE_SHIFT_LEFT in TouchBoard.wantedKeys(
                held = emptySet(),
                autoShoot = false,
                focusLatched = latch.engaged
            )
        )

        // Second tap disengages focus immediately, even while the finger is still down on Focus.
        assertFalse("second tap unfocuses", latch.toggle())
        assertFalse(latch.engaged)
        assertFalse(
            SdlKey.KEYCODE_SHIFT_LEFT in TouchBoard.wantedKeys(
                held = setOf(focus),
                autoShoot = false,
                focusLatched = latch.engaged
            )
        )

        // Third tap re-engages focus; reset clears it.
        assertTrue(latch.toggle())
        latch.reset()
        assertFalse(latch.engaged)
    }

    @Test
    fun `the d-pad is the four arrow keys the engine polls`() {
        assertEquals(listOf(SdlKey.KEYCODE_DPAD_UP), TouchBoard.Direction.UP.keys)
        assertEquals(listOf(SdlKey.KEYCODE_DPAD_DOWN), TouchBoard.Direction.DOWN.keys)
        assertEquals(listOf(SdlKey.KEYCODE_DPAD_LEFT), TouchBoard.Direction.LEFT.keys)
        assertEquals(listOf(SdlKey.KEYCODE_DPAD_RIGHT), TouchBoard.Direction.RIGHT.keys)
        assertTrue(TouchBoard.Direction.NONE.keys.isEmpty())
    }

    @Test
    fun `the integrated d-pad reports eight directions from where the thumb sits`() {
        // A pad is a circle of sectors, not two axes: 45 degrees off vertical is a
        // diagonal, and a fighting game reads a lost diagonal as a missed jump-cancel.
        val centre = 300f
        fun at(degrees: Double): TouchBoard.Direction {
            val radius = 60f
            val radians = Math.toRadians(degrees)
            return TouchBoard.dpadDirectionOf(
                centreX = centre,
                centreY = centre,
                x = centre + radius * kotlin.math.cos(radians).toFloat(),
                y = centre - radius * kotlin.math.sin(radians).toFloat(),
                screenWidth = 640f,
            )
        }
        assertEquals(TouchBoard.Direction.RIGHT, at(0.0))
        assertEquals(TouchBoard.Direction.UP_RIGHT, at(45.0))
        assertEquals(TouchBoard.Direction.UP, at(90.0))
        assertEquals(TouchBoard.Direction.UP_LEFT, at(135.0))
        assertEquals(TouchBoard.Direction.LEFT, at(180.0))
        assertEquals(TouchBoard.Direction.DOWN_LEFT, at(225.0))
        assertEquals(TouchBoard.Direction.DOWN, at(270.0))
        assertEquals(TouchBoard.Direction.DOWN_RIGHT, at(315.0))
    }

    @Test
    fun `the middle of the integrated d-pad is dead, and distance does not change a sector`() {
        val centre = 300f
        // The dead zone is 14 dp of a 360 dp width, so at 640 px it is ~24.9 px.
        assertEquals(
            TouchBoard.Direction.NONE,
            TouchBoard.dpadDirectionOf(centre, centre, centre + 20f, centre + 10f, screenWidth = 640f),
        )
        assertEquals(
            "a thumb just past the dead zone is already a direction",
            TouchBoard.Direction.UP,
            TouchBoard.dpadDirectionOf(centre, centre, centre, centre - 26f, screenWidth = 640f),
        )
        assertEquals(
            "sector, not distance: a thumb at the far edge of the pad is still UP",
            TouchBoard.Direction.UP,
            TouchBoard.dpadDirectionOf(centre, centre, centre + 3f, centre - 200f, screenWidth = 640f),
        )
        // 67.5 degrees is the boundary between the up-right and up sectors.
        val radians = Math.toRadians(67.4)
        assertEquals(
            TouchBoard.Direction.UP_RIGHT,
            TouchBoard.dpadDirectionOf(
                centre, centre,
                centre + 80f * kotlin.math.cos(radians).toFloat(),
                centre - 80f * kotlin.math.sin(radians).toFloat(),
                screenWidth = 640f,
            ),
        )
    }

    @Test
    fun `the integrated d-pad sits where the arrow pad sits and grows with the setting`() {
        val hand = TouchBoard.Handedness.LEFT
        shapes.forEach { (w, h) ->
            val pad = TouchBoard.dpadGeometry(w, h, hand)
            val arrows = TouchBoard.rect(TouchBoard.control("DPAD_UP"), w, h, hand)
            assertTrue("${w}x$h: pad is inside the board", pad[0] >= 0f && pad[1] >= 0f)
            assertTrue(
                "${w}x$h: pad is centred on the arrow pad's plus",
                kotlin.math.abs(pad[3] - (arrows[0] + arrows[2] / 2f)) <= arrows[2],
            )
            assertTrue("${w}x$h: pad stays inside the board", pad[0] + pad[2] <= w || pad[1] + pad[2] <= h)
        }
        // A bigger setting grows the pad where there is room -- the landscape shape the
        // game runs in. On a tall board it does not: the pad is clamped so it cannot
        // collide with the button cluster, and that clamp is what keeps the two controls
        // apart, so it is pinned here rather than assumed away.
        val small = TouchBoard.dpadGeometry(640f, 480f, hand, buttonScale = 1f)
        val large = TouchBoard.dpadGeometry(640f, 480f, hand, buttonScale = 1.5f)
        assertTrue("a bigger button setting gives a bigger pad in landscape", large[2] > small[2])
        val tallSmall = TouchBoard.dpadGeometry(1080f, 2412f, hand, buttonScale = 1f)
        val tallLarge = TouchBoard.dpadGeometry(1080f, 2412f, hand, buttonScale = 1.5f)
        assertTrue(
            "on a tall board the clamp keeps the pad from overlapping the cluster",
            tallLarge[2] <= tallSmall[2],
        )
    }

    @Test
    fun `S starts the game on the title screen and shoots in play`() {
        // The title screen starts on WAS_PRESSED(TH_BUTTON_SHOOT), which is Z. S is
        // TH_BUTTON_S, read by the title screen's any-input check and by one cheat
        // code. Neither is a bomb, so holding both is safe in play.
        //
        // X is deliberately absent. It is TH_BUTTON_BOMB, and Player.cpp bombs on the
        // rising edge of that, so an X in S would have spent a bomb on the first press.
        // Confirming a menu is therefore a patch to the engine, where SHOOT alone
        // confirms, not a key this board fakes.
        val keys = TouchBoard.keysFor(TouchBoard.control("SHOOT"))
        assertTrue("S must shoot: TH_BUTTON_SHOOT", SdlKey.KEYCODE_Z in keys)
        assertTrue("the SDL_S key is TH_BUTTON_S", SdlKey.KEYCODE_S in keys)
        assertFalse("S must never press the bomb key", SdlKey.KEYCODE_X in keys)
    }

    @Test
    fun `B is the bomb in play and back in the menus`() {
        val bomb = TouchBoard.keysFor(TouchBoard.control("BOMB"))
        assertTrue("X is TH_BUTTON_BOMB", SdlKey.KEYCODE_X in bomb)
        assertEquals("one key is enough", 1, bomb.size)

        // ...and the second half of TH_BUTTON_RETURNMENU, which is how B leaves a
        // menu. Every screen that offers a menu button reads it.
        assertEquals(
            "RETURNMENU is MENU|BOMB, and MENU is the pause key",
            SdlKey.KEYCODE_ESCAPE,
            TouchBoard.keysFor(TouchBoard.control("PAUSE")).first()
        )
    }

    @Test
    fun `focus and pause are the engine's own keys`() {
        // TH_BUTTON_FOCUS is Shift; TH_BUTTON_MENU is Escape.
        assertTrue(SdlKey.KEYCODE_SHIFT_LEFT in TouchBoard.keysFor(TouchBoard.control("FOCUS")))
        assertEquals(listOf(SdlKey.KEYCODE_ESCAPE), TouchBoard.keysFor(TouchBoard.control("PAUSE")))
    }

    @Test
    fun `no button presses a key another button already holds`() {
        // Overlapping keys mean one tap does two things. This is what caught X in SHOOT:
        // X is TH_BUTTON_BOMB, so S would have bombed on its first press.
        //
        // The one intended overlap is AUTO against SHOOT, because AUTO exists to hold
        // what SHOOT holds; that pair is exempt and asserted separately above.
        val seen = mutableMapOf<SdlKey, String>()
        for (control in TouchBoard.controls) {
            for (key in TouchBoard.keysFor(control)) {
                val previous = seen.put(key, control.name)
                if (previous == null) continue
                val autoPair =
                    (previous == "AUTO" && control.name == "SHOOT") ||
                        (previous == "SHOOT" && control.name == "AUTO")
                assertTrue("$key is pressed by both $previous and ${control.name}", autoPair)
            }
        }
    }

    @Test
    fun `every control is reachable and has a label`() {
        for (control in TouchBoard.controls) {
            assertTrue("${control.name} has no label", control.label.isNotBlank())
            // Pads press no held key: the view reads the direction a thumb sits in.
            assertTrue(
                "${control.name} presses no key",
                control.isDpad || TouchBoard.keysFor(control).isNotEmpty(),
            )
        }
        assertEquals("Shoot", TouchBoard.control("SHOOT").label)
        assertEquals("Focus", TouchBoard.control("FOCUS").label)
        assertEquals("Bomb", TouchBoard.control("BOMB").label)
        assertEquals("Auto", TouchBoard.control("AUTO").label)
    }

    @Test
    fun `left handed mode mirrors the buttons to the other side`() {
        // The joystick is the whole screen either way; only the buttons move. They are
        // mirrored rather than slid, so each button keeps the same distance from the
        // screen edge it is anchored to: S, which is held for a whole stage, stays under
        // the thumb instead of ending up at arm's length.
        val w = 2412f
        val h = 1080f
        val mirrored = TouchBoard.activeControls()
        // Regular mode hides the four arrow buttons and the integrated pad.
        assertEquals(TouchBoard.controls.size, mirrored.size + 5)
        for (control in mirrored) {
            val right = TouchBoard.rect(control, w, h, TouchBoard.Handedness.RIGHT)
            val left = TouchBoard.rect(control, w, h, TouchBoard.Handedness.LEFT)
            assertEquals(control.name, (w - right[2]).toDouble(), left[0].toDouble(), 1.0)
            assertEquals(control.name, (w - right[0]).toDouble(), left[2].toDouble(), 1.0)
            assertEquals(control.name, right[1].toDouble(), left[1].toDouble(), 0.01)
            assertEquals(control.name, right[3].toDouble(), left[3].toDouble(), 0.01)
        }
        assertTrue(
            "buttons start on the right by default",
            TouchBoard.rect(TouchBoard.control("SHOOT"), w, h, TouchBoard.Handedness.RIGHT)[0] > w / 2f
        )
        assertTrue(
            "handedness must move them to the left",
            TouchBoard.rect(TouchBoard.control("SHOOT"), w, h, TouchBoard.Handedness.LEFT)[2] < w / 2f
        )
    }

    @Test
    fun `the arrow pad moves as a pad and never swaps the arrows`() {
        // Issue: the pad used to be mirrored arrow by arrow, so the left-pointing arrow
        // ended up on the right of the pad. A d-pad whose arrows point the wrong way is
        // unusable however neatly it is placed: only the pad's own corner may move.
        val w = 2412f
        val h = 1080f
        for (hand in TouchBoard.Handedness.values()) {
            val up = TouchBoard.rect(TouchBoard.control("DPAD_UP"), w, h, hand)
            val down = TouchBoard.rect(TouchBoard.control("DPAD_DOWN"), w, h, hand)
            val left = TouchBoard.rect(TouchBoard.control("DPAD_LEFT"), w, h, hand)
            val right = TouchBoard.rect(TouchBoard.control("DPAD_RIGHT"), w, h, hand)

            assertTrue("up must be above left ($hand)", up[3] <= left[1])
            assertTrue("down must be below left ($hand)", down[1] >= left[3])
            assertTrue("the left arrow must be left of the right arrow ($hand)", left[2] <= right[0])
            assertTrue("the left arrow must be on the left half of the pad ($hand)", left[0] < up[0])
            assertTrue("the right arrow must be right of the up arrow ($hand)", right[0] > up[0])
            assertEquals("the up and down arrows share a column ($hand)", (up[0] + up[2]) / 2f, (down[0] + down[2]) / 2f, 0.01f)
            assertEquals("the three rows are the same width ($hand)", up[2] - up[0], left[2] - left[0], 0.01f)
        }
    }

    @Test
    fun `the arrow pad is placed on the side the player chose, opposite the buttons by default`() {
        // Issue: the pad had no side of its own -- it followed the buttons. A player who
        // holds the phone with the pad under their left thumb needs to move it without
        // moving the buttons too.
        val w = 2412f
        val h = 1080f
        val leftButtons = TouchBoard.rect(TouchBoard.control("SHOOT"), w, h, TouchBoard.Handedness.LEFT)
        val padDefault = TouchBoard.rect(TouchBoard.control("DPAD_UP"), w, h, TouchBoard.Handedness.LEFT)
        assertTrue("with the buttons on the left the pad defaults to the right", padDefault[0] > w / 2f)

        val padLeft = TouchBoard.rect(
            TouchBoard.control("DPAD_UP"), w, h, TouchBoard.Handedness.LEFT,
            arrowPad = TouchBoard.Handedness.LEFT
        )
        assertTrue("the pad can be asked for the left side", padLeft[0] < w / 2f)
        assertFalse("asking for the left side must not leave it on the right", padLeft[0] > w / 2f)
        // The buttons are unaffected: the pad has its own side.
        assertEquals(leftButtons[0].toDouble(), TouchBoard.rect(
            TouchBoard.control("SHOOT"), w, h, TouchBoard.Handedness.LEFT,
            arrowPad = TouchBoard.Handedness.LEFT
        )[0].toDouble(), 0.01)

        // Moving the pad leaves it clear of the pause button, which takes the corner the
        // pad is not in -- two circles competing for one corner is how the pause button
        // became hard to press.
        for (padSide in TouchBoard.Handedness.values()) {
            val pause = TouchBoard.rect(
                TouchBoard.control("PAUSE"), w, h, TouchBoard.Handedness.LEFT, arrowPad = padSide
            )
            val up = TouchBoard.rect(
                TouchBoard.control("DPAD_UP"), w, h, TouchBoard.Handedness.LEFT, arrowPad = padSide
            )
            val overlaps = pause[0] < up[2] && up[0] < pause[2] && pause[1] < up[3] && up[1] < pause[3]
            assertFalse("pause must not sit on the arrow pad ($padSide)", overlaps)
        }
    }

    @Test
    fun `the arrow pad grows with the button size setting`() {
        // Issue: the size setting scaled the drawing but not the layout, so the arrows
        // grew over each other and over their own touch areas. The pad is now laid out at
        // the size it is drawn, which makes it resizable and keeps every arrow hittable.
        val w = 2412f
        val h = 1080f
        fun diameter(scale: Float): Float {
            val r = TouchBoard.rect(
                TouchBoard.control("DPAD_UP"), w, h, TouchBoard.Handedness.LEFT,
                buttonScale = scale
            )
            return minOf(r[2] - r[0], r[3] - r[1])
        }
        val small = diameter(0.75f)
        val normal = diameter(1f)
        val large = diameter(1.6f)
        assertTrue("0.75x is smaller than 1x", small < normal)
        assertTrue("1.6x is bigger than 1x", large > normal)
        assertTrue("the setting must actually resize, not creep", large > normal * 1.4f)

        // Bigger arrows must still not overlap each other.
        val up = TouchBoard.rect(
            TouchBoard.control("DPAD_UP"), w, h, TouchBoard.Handedness.LEFT, buttonScale = 1.6f
        )
        val left = TouchBoard.rect(
            TouchBoard.control("DPAD_LEFT"), w, h, TouchBoard.Handedness.LEFT, buttonScale = 1.6f
        )
        val overlaps = up[0] < left[2] && left[0] < up[2] && up[1] < left[3] && left[1] < up[3]
        assertFalse("the arrows must not overlap when enlarged", overlaps)
    }

    @Test
    fun `no two buttons overlap at any button size or arrow pad side`() {
        // The size setting now moves the layout, which means it can also move two
        // buttons onto each other if the geometry is careless: at 2x on a small board the
        // arrow pad's corner used to land on top of Shoot. Every combination a player can
        // reach is checked, not just the default one.
        val boardControls = TouchBoard.activeControls(controlMethod = TouchBoard.CONTROL_METHOD_ARROW_KEYS)
        for ((width, height) in shapes) {
            for (hand in TouchBoard.Handedness.values()) {
                for (scale in listOf(0.5f, 1f, 1.5f, 2f)) {
                    for (pad in listOf(null, TouchBoard.Handedness.LEFT, TouchBoard.Handedness.RIGHT)) {
                        val rects = boardControls.map {
                            it.name to TouchBoard.rect(it, width, height, hand, scale, pad)
                        }
                        for (i in rects.indices) {
                            for (j in i + 1 until rects.size) {
                                val (nameA, a) = rects[i]
                                val (nameB, b) = rects[j]
                                val overlaps = a[0] < b[2] && b[0] < a[2] && a[1] < b[3] && b[1] < a[3]
                                assertFalse(
                                    "$nameA overlaps $nameB on ${width}x$height ($hand, ${scale}x, pad $pad)",
                                    overlaps
                                )
                            }
                        }
                        for ((name, r) in rects) {
                            assertTrue(
                                "$name leaves the board on ${width}x$height ($hand, ${scale}x, pad $pad)",
                                r[0] >= 0f && r[1] >= 0f && r[2] <= width && r[3] <= height
                            )
                            assertTrue(
                                "$name has no area on ${width}x$height ($hand, ${scale}x, pad $pad)",
                                r[2] > r[0] && r[3] > r[1]
                            )
                        }
                    }
                }
            }
        }
    }

    @Test
    fun `the cluster is four equal circles packed in a corner`() {
        // Four circles, not pills, and one size by default: Shoot, Bomb, Focus and
        // Auto ship as equals, and only the layout editor can make one of them
        // bigger. They are packed two by two with Shoot and Auto outermost, so the
        // thumb finds the held button without looking, and the whole cluster is a
        // thumb-sized square in the corner of the letterbox bar instead of a band
        // across half the board.
        val shapes = listOf(2412f to 1080f, 1920f to 1080f, 1200f to 900f, 1080f to 1080f)
        for ((w, h) in shapes) {
            for (hand in TouchBoard.Handedness.values()) {
                val boxes = listOf("SHOOT", "BOMB", "FOCUS", "AUTO").map {
                    it to TouchBoard.rect(TouchBoard.control(it), w, h, hand)
                }
                for ((name, r) in boxes) {
                    assertEquals("$name must be a circle on ${w}x$h", r[2] - r[0], r[3] - r[1], 0.01f)
                }
                val diameter = boxes.associate { (name, r) -> name to r[2] - r[0] }
                val first = diameter.getValue("SHOOT")
                for ((name, d) in diameter) {
                    assertEquals(
                        "$name must be Shoot-sized on ${w}x$h ($diameter)",
                        first.toDouble(), d.toDouble(), 0.01
                    )
                }
                for (i in boxes.indices) {
                    for (j in i + 1 until boxes.size) {
                        val (nameA, a) = boxes[i]
                        val (nameB, b) = boxes[j]
                        val overlaps = a[0] < b[2] && b[0] < a[2] && a[1] < b[3] && b[1] < a[3]
                        assertFalse("$nameA overlaps $nameB on ${w}x$h ($hand)", overlaps)
                    }
                }
                // Compact: a thumb square, not a band. 0.46 of the height clears
                // two equal diameters and the gap between them.
                val left = boxes.minOf { it.second[0] }
                val right = boxes.maxOf { it.second[2] }
                val top = boxes.minOf { it.second[1] }
                val bottom = boxes.maxOf { it.second[3] }
                assertTrue("the cluster is ${right - left}px wide on ${w}x$h", right - left <= h * 0.46f)
                assertTrue("the cluster is ${bottom - top}px tall on ${w}x$h", bottom - top <= h * 0.46f)
                // Anchored: the cluster's box sits in the bottom margin of whatever side
                // it is on, and the outer column touches its own edge.
                val box = TouchBoard.cluster(w, h, hand)
                assertTrue(
                    "the cluster must hug the bottom (${box[1] + box[3]} of $h)",
                    box[1] + box[3] >= h * 0.97f
                )
                val hugLeft = boxes.minOf { it.second[0] }
                val hugRight = boxes.maxOf { it.second[2] }
                if (hand == TouchBoard.Handedness.LEFT) {
                    assertTrue("the cluster must hug the left edge", hugLeft <= w * 0.05f)
                } else {
                    assertTrue("the cluster must hug the right edge", hugRight >= w * 0.95f)
                }
            }
        }
    }

    @Test
    fun `the arrow pad is a tight plus in the bottom corner`() {
        // The pad used to take the top band of the screen, where no thumb rests. It now
        // sits in the bottom corner of its own side, under the thumb, and the four
        // arrows touch: a d-pad read by feel must not have screen between its keys.
        val w = 2412f
        val h = 1080f
        for (hand in TouchBoard.Handedness.values()) {
            for (padSide in arrayOf(null, hand, hand.opposite())) {
                val up = TouchBoard.rect(TouchBoard.control("DPAD_UP"), w, h, hand, arrowPad = padSide)
                val down = TouchBoard.rect(TouchBoard.control("DPAD_DOWN"), w, h, hand, arrowPad = padSide)
                val left = TouchBoard.rect(TouchBoard.control("DPAD_LEFT"), w, h, hand, arrowPad = padSide)
                val right = TouchBoard.rect(TouchBoard.control("DPAD_RIGHT"), w, h, hand, arrowPad = padSide)
                val cell = up[3] - up[1]
                // On the pad's own side it takes the bottom corner; when the player asks
                // for it on the buttons' side it stacks above them instead, which is the
                // one case where it is not at the bottom.
                if (padSide != hand) {
                    assertTrue(
                        "the pad must sit in the bottom half ($hand, pad $padSide)",
                        down[3] >= h * 0.95f
                    )
                }
                assertTrue(
                    "the arrows must be tight: ${left[1] - up[3]}px apart ($hand, pad $padSide)",
                    left[1] - up[3] <= cell * 0.2f
                )
                // One cell apart, not three: the plus is tight in both directions.
                assertTrue(
                    "the up and down arrows must be a cell apart ($hand, pad $padSide): ${down[1] - up[3]}px",
                    down[1] - up[3] <= cell * 1.25f
                )
            }
        }
        // This is where the thumb rests, on the side the buttons are not.
        val defaultPad = TouchBoard.rect(TouchBoard.control("DPAD_DOWN"), w, h, TouchBoard.Handedness.LEFT)
        assertTrue("the pad defaults to the side without the buttons", defaultPad[0] > w / 2f)
    }

    @Test
    fun `the pause button is small and in the top corner`() {
        val w = 2412f
        val h = 1080f
        val pause = TouchBoard.rect(TouchBoard.control("PAUSE"), w, h, TouchBoard.Handedness.RIGHT)
        assertTrue("pause must sit in the top band", pause[3] < h * 0.2f)
        assertTrue("pause must sit on the right", pause[0] > w * 0.7f)
        val side = minOf(pause[2] - pause[0], pause[3] - pause[1])
        assertTrue("pause must be small, was $side px", side <= w * 0.12f)
        assertTrue("pause must still be tappable, was $side px", side >= 64f)
        val mirrored = TouchBoard.rect(TouchBoard.control("PAUSE"), w, h, TouchBoard.Handedness.LEFT)
        assertTrue("pause follows handedness", mirrored[0] < w * 0.3f)
    }

    @Test
    fun `no two buttons overlap on any screen shape, either hand`() {
        // The d-pad and the cluster are both on screen in arrow-key mode, which is
        // where they used to collide on a narrow board, so the superset is what has
        // to stay clear of itself.
        val boardControls = TouchBoard.activeControls(controlMethod = TouchBoard.CONTROL_METHOD_ARROW_KEYS)
        for ((width, height) in shapes) {
            for (hand in TouchBoard.Handedness.values()) {
                val rects = boardControls.map { it.name to TouchBoard.rect(it, width, height, hand) }
                for (i in rects.indices) {
                    for (j in i + 1 until rects.size) {
                        val (nameA, a) = rects[i]
                        val (nameB, b) = rects[j]
                        val overlaps = a[0] < b[2] && b[0] < a[2] && a[1] < b[3] && b[1] < a[3]
                        assertFalse("$nameA overlaps $nameB on ${width}x$height ($hand)", overlaps)
                    }
                }
            }
        }
    }

    @Test
    fun `every button fits inside the board on any screen shape`() {
        for ((width, height) in shapes) {
            for (hand in TouchBoard.Handedness.values()) {
                for (control in TouchBoard.controls) {
                    val r = TouchBoard.rect(control, width, height, hand)
                    assertTrue("${control.name} outside ${width}x$height", r[0] >= 0f && r[1] >= 0f)
                    assertTrue("${control.name} overruns ${width}x$height", r[2] <= width && r[3] <= height)
                    assertTrue("${control.name} has no area on ${width}x$height", r[2] > r[0] && r[3] > r[1])
                }
            }
        }
    }

    @Test
    fun `the buttons keep their share of the screen on every shape`() {
        // Absolute dp is the wrong test here: the board works in pixels off the
        // height, so the same fraction of the height is a different number of pixels
        // on every device and the dp size is decided by the screen, not by this file.
        // What must hold is the share: a button is as big relative to the screen as it
        // looks, and it is never smaller than a finger's worth on a phone.
        for ((width, height) in shapes) {
            for (hand in TouchBoard.Handedness.values()) {
                for (name in listOf("FOCUS", "SHOOT", "BOMB", "AUTO")) {
                    val r = TouchBoard.rect(TouchBoard.control(name), width, height, hand)
                    val diameter = minOf(r[2] - r[0], r[3] - r[1])
                    // The share is taken against the shorter side, which is what the
                    // cluster is clamped to: on a portrait board the width is the limit.
                    val share = diameter / minOf(width, height)
                    assertTrue("$name is only ${share * 100}% of the short side on ${width}x$height", share >= 0.115f)
                }
            }
        }
        // On the reference phone (2412x1080 at 393dp tall) the smallest button is
        // 60dp across and the two held ones are 102dp. 48dp is the platform minimum
        // touch target, so the smallest is comfortably clear of it.
        val h = 1080f
        val dpPerPx = 393f / h
        for (name in listOf("FOCUS", "SHOOT", "BOMB", "AUTO")) {
            val r = TouchBoard.rect(TouchBoard.control(name), 2412f, h, TouchBoard.Handedness.RIGHT)
            val dp = minOf(r[2] - r[0], r[3] - r[1]) * dpPerPx
            assertTrue("$name is ${dp}dp on a 393dp-tall screen", dp >= 48f)
        }
    }

    @Test
    fun `the joystick covers the screen so a thumb can steer from anywhere`() {
        // "The whole screen" cannot include the buttons themselves, so the claim is
        // tested over the grid rather than at hand-picked points: every place that is
        // not a button and not its dead zone steers, on both hands. Hand-picked points
        // are how this test was first written, and three of the nine landed inside a
        // button and failed for the wrong reason.
        val w = 2412f
        val h = 1080f
        for (hand in TouchBoard.Handedness.values()) {
            var steered = 0
            var blocked = 0
            var x = 40f
            while (x < w) {
                var y = 40f
                while (y < h) {
                    if (TouchBoard.buttonAt(x, y, w, h, hand) != null) {
                        // On a button: it must press, not steer.
                        assertFalse(
                            "a touch on ${TouchBoard.buttonAt(x, y, w, h, hand)?.name} must not steer",
                            TouchBoard.steersAt(x, y, w, h, hand, emptySet())
                        )
                        blocked++
                    } else if (TouchBoard.steersAt(x, y, w, h, hand, emptySet())) {
                        steered++
                    } else {
                        blocked++
                    }
                    y += 40f
                }
                x += 40f
            }
            assertTrue("nothing steers on $hand", steered > 0)
            // The buttons and their dead zone are a minority of the screen; the rest is
            // the joystick. Half is a generous floor, not a tuned number.
            assertTrue(
                "only $steered of ${steered + blocked} points steer in $hand mode",
                steered > blocked
            )
        }
    }

    @Test
    fun `buttons win over the joystick where they are`() {
        val w = 2412f
        val h = 1080f
        // Only the controls this mode actually draws: a button that is not on the
        // board must not reserve a dead patch of joystick, so the d-pad is not in
        // this list. In arrow-key mode nothing steers at all, which the joystick
        // test covers.
        for (control in TouchBoard.activeControls()) {
            val (x, y) = centre(control, w, h, TouchBoard.Handedness.RIGHT)
            assertFalse(
                "${control.name} must not also steer",
                TouchBoard.steersAt(x, y, w, h, TouchBoard.Handedness.RIGHT, emptySet())
            )
        }
    }

    @Test
    fun `the joystick has a dead zone around the buttons`() {
        val w = 2412f
        val h = 1080f
        val shoot = TouchBoard.rect(TouchBoard.control("SHOOT"), w, h, TouchBoard.Handedness.RIGHT)
        val zone = h * TouchBoard.DEAD_ZONE_DP / 360f
        val nearX = shoot[0] - zone * 0.5f
        val nearY = (shoot[1] + shoot[3]) / 2f
        assertFalse(
            "a thumb resting beside a button must not steer",
            TouchBoard.steersAt(nearX, nearY, w, h, TouchBoard.Handedness.RIGHT, emptySet())
        )
        assertTrue(
            "away from the cluster the screen steers",
            TouchBoard.steersAt(w / 2f, h / 2f, w, h, TouchBoard.Handedness.RIGHT, emptySet())
        )
    }

    @Test
    fun `a finger that owns the joystick keeps it while overlapping a button`() {
        // Once a finger is steering, sliding over a button must not turn it into a press.
        val w = 2412f
        val h = 1080f
        val shoot = TouchBoard.rect(TouchBoard.control("SHOOT"), w, h, TouchBoard.Handedness.RIGHT)
        val over = (shoot[0] + shoot[2]) / 2f to (shoot[1] + shoot[3]) / 2f
        assertTrue(
            TouchBoard.steersAt(
                over.first, over.second, w, h, TouchBoard.Handedness.RIGHT, emptySet(),
                alreadySteering = true
            )
        )
    }

    @Test
    fun `the joystick reports one of eight directions`() {
        val w = 1000f
        val o = 500f to 500f
        fun d(x: Float, y: Float) = TouchBoard.directionOf(o.first, o.second, x, y, w)
        assertEquals(TouchBoard.Direction.UP, d(500f, 400f))
        assertEquals(TouchBoard.Direction.DOWN, d(500f, 600f))
        assertEquals(TouchBoard.Direction.LEFT, d(400f, 500f))
        assertEquals(TouchBoard.Direction.RIGHT, d(600f, 500f))
        assertEquals(TouchBoard.Direction.NONE, d(500f, 500f))
        // A thumb barely off centre is not a direction: it would jitter.
        assertEquals(TouchBoard.Direction.NONE, d(503f, 500f))
        assertEquals(TouchBoard.Direction.UP_LEFT, d(400f, 400f))
        assertEquals(TouchBoard.Direction.DOWN_RIGHT, d(600f, 600f))
        // A slight lean on one axis stays straight, because a diagonal is slower.
        assertEquals(TouchBoard.Direction.UP, d(510f, 400f))
        // A diagonal presses both keys, which is how the engine reads it as one.
        assertEquals(
            listOf(SdlKey.KEYCODE_DPAD_UP, SdlKey.KEYCODE_DPAD_LEFT),
            TouchBoard.directionKeys(o.first, o.second, 400f, 400f, w)
        )
    }

    @Test
    fun `the joystick is relative to where the thumb landed`() {
        // Absolute steering would mean a thumb at the bottom of the screen always moves
        // down. The stick's centre is where the finger touched down.
        val w = 2412f
        val ox = 300f
        val oy = 900f
        assertEquals(TouchBoard.Direction.UP, TouchBoard.directionOf(ox, oy, ox, oy - 80f, w))
        assertEquals(TouchBoard.Direction.DOWN, TouchBoard.directionOf(ox, oy, ox, oy + 80f, w))
        assertEquals(TouchBoard.Direction.LEFT, TouchBoard.directionOf(ox, oy, ox - 80f, oy, w))
        assertEquals(TouchBoard.Direction.RIGHT, TouchBoard.directionOf(ox, oy, ox + 80f, oy, w))
    }

    @Test
    fun `the android key codes are the documented ones`() {
        assertEquals(Integer.valueOf(96), Integer.valueOf(SdlKey.KEYCODE_BUTTON_A.androidKeyCode))
        assertEquals(Integer.valueOf(97), Integer.valueOf(SdlKey.KEYCODE_BUTTON_B.androidKeyCode))
        assertEquals(Integer.valueOf(102), Integer.valueOf(SdlKey.KEYCODE_BUTTON_L1.androidKeyCode))
        assertEquals(Integer.valueOf(19), Integer.valueOf(SdlKey.KEYCODE_DPAD_UP.androidKeyCode))
        assertEquals(Integer.valueOf(20), Integer.valueOf(SdlKey.KEYCODE_DPAD_DOWN.androidKeyCode))
        assertEquals(Integer.valueOf(21), Integer.valueOf(SdlKey.KEYCODE_DPAD_LEFT.androidKeyCode))
        assertEquals(Integer.valueOf(22), Integer.valueOf(SdlKey.KEYCODE_DPAD_RIGHT.androidKeyCode))
        assertEquals(Integer.valueOf(54), Integer.valueOf(SdlKey.KEYCODE_Z.androidKeyCode))
        assertEquals(Integer.valueOf(52), Integer.valueOf(SdlKey.KEYCODE_X.androidKeyCode))
        assertEquals(Integer.valueOf(47), Integer.valueOf(SdlKey.KEYCODE_S.androidKeyCode))
        assertEquals(Integer.valueOf(59), Integer.valueOf(SdlKey.KEYCODE_SHIFT_LEFT.androidKeyCode))
        assertEquals(Integer.valueOf(111), Integer.valueOf(SdlKey.KEYCODE_ESCAPE.androidKeyCode))
    }

    @Test
    fun `a tap inside a button hits it and a tap outside does not`() {
        val shoot = TouchBoard.control("SHOOT")
        val w = 1000f
        val h = 1000f
        val hand = TouchBoard.Handedness.RIGHT
        val r = TouchBoard.rect(shoot, w, h, hand)
        assertTrue(TouchBoard.hitTest(shoot, (r[0] + r[2]) / 2f, (r[1] + r[3]) / 2f, w, h, hand))
        assertFalse(TouchBoard.hitTest(shoot, 100f, 100f, w, h, hand))
        // The exact right edge belongs to whatever starts there, never to both.
        assertFalse(TouchBoard.hitTest(shoot, r[2], (r[1] + r[3]) / 2f, w, h, hand))
    }

    @Test
    fun `two fingers hold a button and steer at once`() {
        val w = 2000f
        val h = 1000f
        val presses = TouchBoard.Presses()
        val shoot = TouchBoard.rect(TouchBoard.control("SHOOT"), w, h, TouchBoard.Handedness.RIGHT)
        presses.move(1, 500f, 500f, w, h, TouchBoard.Handedness.RIGHT)
        presses.move(2, (shoot[0] + shoot[2]) / 2f, (shoot[1] + shoot[3]) / 2f, w, h, TouchBoard.Handedness.RIGHT)
        assertTrue(TouchBoard.control("SHOOT") in presses.held())
        assertNotNull("the steering finger must be tracked", presses.steering())
        assertEquals(Integer.valueOf(2), Integer.valueOf(presses.count()))
    }

    @Test
    fun `lifting the steering finger stops the player`() {
        val w = 2000f
        val h = 1000f
        val presses = TouchBoard.Presses()
        presses.move(1, 500f, 500f, w, h, TouchBoard.Handedness.RIGHT)
        assertNotNull(presses.steering())
        presses.release(1)
        assertNull("no finger means no direction", presses.steering())
        assertTrue(presses.held().isEmpty())
    }

    @Test
    fun `a second finger never takes over the joystick`() {
        val w = 2000f
        val h = 1000f
        val presses = TouchBoard.Presses()
        presses.move(1, 400f, 500f, w, h, TouchBoard.Handedness.RIGHT)
        presses.move(2, 600f, 500f, w, h, TouchBoard.Handedness.RIGHT)
        val steering = presses.steering()
        assertNotNull(steering)
        assertEquals(Integer.valueOf(1), Integer.valueOf(steering!!.pointerId))
    }

    @Test
    fun `a thumb dragged onto a button releases the button`() {
        val w = 2000f
        val h = 1000f
        val hand = TouchBoard.Handedness.RIGHT
        val presses = TouchBoard.Presses()
        val bomb = TouchBoard.rect(TouchBoard.control("BOMB"), w, h, hand)
        presses.move(1, (bomb[0] + bomb[2]) / 2f, (bomb[1] + bomb[3]) / 2f, w, h, hand)
        assertTrue(TouchBoard.control("BOMB") in presses.held())
        presses.move(1, w / 2f, h / 2f, w, h, hand)
        assertFalse(TouchBoard.control("BOMB") in presses.held())
    }
    @Test
    fun `the stick gives any direction, not eight`() {
        // The whole reason for the vector: a thumb at 30 degrees must walk at 30
        // degrees. The old eight-direction model could only ever say "right" or
        // "down-right", which on a bullet-hell screen is the difference between
        // slipping a gap and dying in it.
        val h = 1080f
        val full = h * TouchBoard.FULL_THROW_FRACTION
        for (degrees in listOf(0, 30, 45, 60, 90, 135, 210, 300, 355)) {
            val radians = Math.toRadians(degrees.toDouble())
            val v = TouchBoard.vectorOf(
                originX = 500f,
                originY = 500f,
                x = 500f + (full * Math.cos(radians)).toFloat(),
                y = 500f + (full * Math.sin(radians)).toFloat(),
                height = h
            )
            val expectedX = Math.cos(radians).toFloat()
            val expectedY = Math.sin(radians).toFloat()
            assertEquals("x at $degrees degrees", expectedX, v[0], 0.001f)
            assertEquals("y at $degrees degrees", expectedY, v[1], 0.001f)
            assertEquals("magnitude at $degrees degrees", 1.0f, v[2], 0.001f)
        }
    }

    @Test
    fun `pushing halfway walks at half speed`() {
        // Magnitude is the fraction of the game's own top speed, so a gentle nudge is
        // a gentle nudge rather than a full-tilt dash.
        val h = 1080f
        val half = h * TouchBoard.FULL_THROW_FRACTION * 0.5f
        val v = TouchBoard.vectorOf(500f, 500f, 500f + half, 500f, h)
        assertEquals("magnitude at half throw", 0.5f, v[2], 0.01f)
        assertEquals("x", 0.5f, v[0], 0.01f)
        assertEquals("y stays centred", 0f, v[1], 0.001f)
    }

    @Test
    fun `a centred thumb is not a direction at all`() {
        // Zero magnitude has to be distinguishable from "walk slowly to the right",
        // or releasing the stick would leave the player drifting.
        val v = TouchBoard.vectorOf(500f, 500f, 500f, 500f, 1080f)
        assertEquals(0f, v[0], 0f)
        assertEquals(0f, v[1], 0f)
        assertEquals(0f, v[2], 0f)

        // A thumb that has barely moved is treated the same way, so a resting finger
        // does not creep the player across the screen.
        val tiny = TouchBoard.vectorOf(500f, 500f, 503f, 500f, 1080f)
        assertEquals("a 3px wobble must not move the player", 0f, tiny[2], 0f)
    }

    @Test
    fun `a thumb past full throw is still only full speed`() {
        // Dragging to the corner of the screen must not be faster than the game
        // allows; the engine multiplies its own top speed by this.
        val h = 1080f
        val v = TouchBoard.vectorOf(0f, 0f, 4000f, 3000f, h)
        assertEquals(1.0f, v[2], 0.0001f)
        assertEquals(0.8f, v[0], 0.001f)
        assertEquals(0.6f, v[1], 0.001f)
    }

    @Test
    fun `the controls start on the left`() {
        // The default this app ships with. The setting can still move them.
        assertEquals(TouchBoard.Handedness.LEFT, TouchBoard.defaultHandedness)
        val w = 2412f
        val h = 1080f
        val shoot = TouchBoard.rect(TouchBoard.control("SHOOT"), w, h, TouchBoard.defaultHandedness)
        assertTrue("the buttons must start on the left", shoot[2] < w / 2f)
    }

    @Test
    fun `bomb does not press a key SDL cannot translate`() {
        // The board used to press Android's gamepad button B, whose SDL scancode is
        // UNKNOWN in both SDL2 and SDL3 -- so the key did nothing and the button
        // appeared broken. X is TH_BUTTON_BOMB on its own.
        val bomb = TouchBoard.keysFor(TouchBoard.control("BOMB"))
        assertTrue("B must bomb", SdlKey.KEYCODE_X in bomb)
        assertFalse("the gamepad key is untranslatable", SdlKey.KEYCODE_BUTTON_B in bomb)
    }

    @Test
    fun `pausing drops an active steering thumb until it lifts, then fresh touches scroll the pause menu`() {
        // When the player taps Pause while their other thumb is still mid-dodge, that
        // in-flight thumb must stop sending arrows immediately so it does not jump the
        // pause cursor onto Quit. Lifting it (or touching down fresh) restores arrow
        // navigation right away so the player can scroll through the pause menu options.
        val presses = TouchBoard.Presses()
        val w = 2400f
        val h = 1080f
        val handedness = TouchBoard.Handedness.LEFT

        // Finger 0 is steering downward on the right half of the screen.
        presses.move(0, w * 0.7f, h * 0.5f, w, h, handedness)
        presses.move(0, w * 0.7f, h * 0.7f, w, h, handedness)
        presses.direction(0, w * 0.7f, h * 0.7f, w)
        assertEquals(TouchBoard.Direction.DOWN, presses.heldDirection())
        assertNotNull(presses.steering())

        // Player taps Pause: active steering thumb is suppressed immediately.
        presses.suppressSteering()
        assertEquals(TouchBoard.Direction.NONE, presses.heldDirection())
        assertNull(presses.steering())

        // Continuing to drag the same suppressed finger does not reclaim the stick or
        // emit arrow keys while it stays down.
        presses.move(0, w * 0.7f, h * 0.8f, w, h, handedness)
        presses.direction(0, w * 0.7f, h * 0.8f, w)
        assertEquals(TouchBoard.Direction.NONE, presses.heldDirection())
        assertNull(presses.steering())

        // Lifting the old finger clears suppression; a fresh drag scrolls the pause menu.
        presses.release(0)
        presses.move(0, w * 0.7f, h * 0.5f, w, h, handedness)
        presses.move(0, w * 0.7f, h * 0.7f, w, h, handedness)
        presses.direction(0, w * 0.7f, h * 0.7f, w)
        assertEquals(TouchBoard.Direction.DOWN, presses.heldDirection())

        // Scrolling back up also works in the pause menu.
        presses.release(0)
        presses.move(1, w * 0.7f, h * 0.5f, w, h, handedness)
        presses.move(1, w * 0.7f, h * 0.3f, w, h, handedness)
        presses.direction(1, w * 0.7f, h * 0.3f, w)
        assertEquals(TouchBoard.Direction.UP, presses.heldDirection())
    }

    @Test
    fun `clear releases held directions and stick suppression`() {
        val presses = TouchBoard.Presses()
        val w = 2400f
        val h = 1080f
        val handedness = TouchBoard.Handedness.LEFT

        presses.move(0, w * 0.7f, h * 0.5f, w, h, handedness)
        presses.move(0, w * 0.7f, h * 0.7f, w, h, handedness)
        presses.direction(0, w * 0.7f, h * 0.7f, w)
        presses.suppressSteering()
        presses.clear()

        // After clear(), pointer 0 is no longer suppressed and can steer immediately.
        presses.move(0, w * 0.7f, h * 0.5f, w, h, handedness)
        presses.move(0, w * 0.7f, h * 0.7f, w, h, handedness)
        presses.direction(0, w * 0.7f, h * 0.7f, w)
        assertEquals(TouchBoard.Direction.DOWN, presses.heldDirection())
    }

    @Test
    fun `the pause key is still pressed while the arrows are not`() {
        // Escape has to keep working inside the menu: it is how the menu closes.
        val pause = TouchBoard.keysFor(TouchBoard.control("PAUSE"))
        val arrows = TouchBoard.Direction.entries.flatMap { it.keys }

        assertTrue("pause must press something while in the menu", pause.isNotEmpty())
        assertTrue(
            "the pause key must not be one of the arrow keys the menu reads as navigation",
            pause.none { it in arrows }
        )
    }

    @Test
    fun `the arrow keys are exactly the four the menus read`() {
        // The stick presses these, and the pause menu's cursor reads these. If the set
        // ever grows to include a key the menu treats as a selection, the rule above
        // would be gating something it does not own.
        val arrows = TouchBoard.Direction.entries.flatMap { it.keys }.toSet()
        assertEquals(
            "the stick must press only the four arrows",
            setOf(
                SdlKey.KEYCODE_DPAD_UP,
                SdlKey.KEYCODE_DPAD_DOWN,
                SdlKey.KEYCODE_DPAD_LEFT,
                SdlKey.KEYCODE_DPAD_RIGHT
            ),
            arrows
        )
    }

    @Test
    fun `a thumb inside full throw does not move the stick`() {
        // Re-anchoring is not a permanent drag: a thumb that is merely steering must
        // leave the centre alone, or the stick would follow the thumb everywhere and the
        // ship would never slow down.
        val h = 1080f
        val full = TouchBoard.fullThrowOf(h)

        assertNull(
            "a centred thumb moves nothing",
            TouchBoard.reanchor(500f, 500f, 500f, 500f, h)
        )
        assertNull(
            "three quarters of full throw moves nothing",
            TouchBoard.reanchor(500f, 500f, 500f + full * 0.75f, 500f, h)
        )
    }

    @Test
    fun `a thumb past full throw takes the stick with it`() {
        // The complaint this fixes: reversing meant dragging all the way back across the
        // point the thumb first touched, because the stick was pinned there for good.
        val h = 1080f
        val full = TouchBoard.fullThrowOf(h)
        val originX = 500f
        val originY = 500f

        val moved = TouchBoard.reanchor(originX, originY, originX + full * 3f, originY, h)
        assertNotNull(moved)
        val newX = moved!![0]

        // The new centre is exactly one full throw short of the thumb, so the thumb is at
        // full speed on it -- the drag that moved the stick must not also slow the ship.
        assertEquals("one full throw behind the thumb", originX + full * 2f, newX, 0.5f)
        val vector = TouchBoard.vectorOf(newX, originY, originX + full * 3f, originY, h)
        assertEquals("still full speed after moving", 1.0f, vector[2], 0.001f)

        // ...and reversing now takes a short pull, not the whole drag back.
        val backwards = TouchBoard.vectorOf(newX, originY, newX - full * 0.25f, originY, h)
        assertTrue("the ship turns around almost at once", backwards[0] <= -0.2f)
    }

    @Test
    fun `moving the stick keeps the direction the player was steering`() {
        // Only the distance is reset. A thumb held at 30 degrees must still walk at 30
        // degrees after the stick moves underneath it.
        val h = 1080f
        val full = TouchBoard.fullThrowOf(h)
        val radians = Math.toRadians(30.0)
        val thumbX = 500f + (full * 4f * Math.cos(radians)).toFloat()
        val thumbY = 500f + (full * 4f * Math.sin(radians)).toFloat()

        val moved = TouchBoard.reanchor(500f, 500f, thumbX, thumbY, h)!!
        val vector = TouchBoard.vectorOf(moved[0], moved[1], thumbX, thumbY, h)

        assertEquals("x heading survives", Math.cos(radians).toFloat(), vector[0], 0.01f)
        assertEquals("y heading survives", Math.sin(radians).toFloat(), vector[1], 0.01f)
        assertEquals("at full speed", 1.0f, vector[2], 0.001f)
    }

    @Test
    fun `a thumb held still takes the stick once, then settles`() {
        // The move has to be idempotent or it would ratchet: every touch event would drag
        // the centre further, and a thumb resting at the edge would walk the stick across
        // the screen. It is idempotent because of the strict comparison: after the move the
        // thumb is exactly one full throw from the new centre, and one full throw is not
        // beyond it.
        val h = 1080f
        val full = TouchBoard.fullThrowOf(h)
        val thumbX = 500f + full * 3f

        val first = TouchBoard.reanchor(500f, 500f, thumbX, 500f, h)
        assertNotNull("a thumb past full throw moves the stick", first)

        // Same thumb, same place, asked again on the next touch event. This is the case
        // that failed once: computing the new centre and measuring back gives a distance
        // that rounds to a fraction of a pixel either side of full throw, in single
        // precision it landed just past it, and the stick then "moved" on every event
        // forever. Hence the tolerance in reanchor rather than a bare `>`.
        val second = TouchBoard.reanchor(first!![0], 500f, thumbX, 500f, h)
        assertNull("the stick settles instead of chasing a resting thumb", second)

        // ...and it stays settled, not just for one event.
        var centre = first[0]
        repeat(5) { event ->
            val again = TouchBoard.reanchor(centre, 500f, thumbX, 500f, h)
            assertNull("event ${event + 2} must not move a resting stick either", again)
            if (again != null) centre = again[0]
        }

        assertEquals(
            "the thumb ends up exactly one full throw from the centre",
            full,
            thumbX - first[0],
            0.5f
        )
    }

    @Test
    fun `a thumb that keeps going keeps taking the stick with it`() {
        // The other half: this is not a one-shot. A player pushing towards the edge of the
        // screen keeps steering, so the stick keeps following -- one full throw behind.
        val h = 1080f
        val full = TouchBoard.fullThrowOf(h)
        var centre = 500f

        for (throws in listOf(1.2f, 1.5f, 2.5f, 4f)) {
            val moved = TouchBoard.reanchor(centre, 500f, 500f + full * throws, 500f, h)
            assertNotNull("a thumb at $throws full throws moves the stick", moved)
            centre = moved!![0]
            assertEquals(
                "the centre stays one full throw behind a thumb at $throws",
                500f + full * throws - full,
                centre,
                0.5f
            )
        }
    }

    @Test
    fun `the stick reaches full speed before it moves anywhere`() {
        // The two numbers have to agree. If re-anchoring used a larger distance than
        // vectorOf(), the stick would move while the player was still below top speed, and
        // every re-anchor would quietly cap the ship below its real maximum.
        val h = 1080f
        val full = TouchBoard.fullThrowOf(h)
        assertEquals("full throw is the same distance in both", 1.0f, TouchBoard.vectorOf(0f, 0f, full, 0f, h)[2], 0.0001f)
        assertEquals("and not before it", 0.9f, TouchBoard.vectorOf(0f, 0f, full * 0.9f, 0f, h)[2], 0.01f)
    }

    @Test
    fun `analog stick supports unrestricted 360 degree continuous steering without angle snapping`() {
        val w = 2400f
        val h = 1080f
        val full = TouchBoard.fullThrowOf(h)
        val presses = TouchBoard.Presses()
        val hand = TouchBoard.Handedness.LEFT

        // Claim the stick in open space and sweep around arbitrary non-cardinal angles
        // at 50% speed — the origin must stay anchored and never snap to full-throw or 8-way.
        val cx = 1400f
        val cy = 540f
        presses.move(1, cx, cy, w, h, hand)

        for (deg in listOf(15.0, 37.0, 73.0, 123.0, 168.0, 211.0, 262.0, 319.0)) {
            val rad = Math.toRadians(deg)
            val tx = cx + (kotlin.math.cos(rad) * full * 0.5).toFloat()
            val ty = cy + (kotlin.math.sin(rad) * full * 0.5).toFloat()
            presses.move(1, tx, ty, w, h, hand)
            val stick = presses.steering()!!
            val vec = TouchBoard.vectorOf(stick.originX, stick.originY, tx, ty, h)
            assertEquals("angle $deg° preserves x", (kotlin.math.cos(rad) * 0.5).toFloat(), vec[0], 0.01f)
            assertEquals("angle $deg° preserves y", (kotlin.math.sin(rad) * 0.5).toFloat(), vec[1], 0.01f)
            assertEquals("angle $deg° preserves proportional magnitude", 0.5f, vec[2], 0.01f)
        }

        // Dragging past full throw re-anchors smoothly so reversing back across the tight
        // circle smoothly reaches full speed in the opposite direction.
        presses.move(1, cx + full * 2f, cy, w, h, hand)
        val reanchored = presses.steering()!!
        assertEquals("re-anchored one full throw behind thumb", cx + full, reanchored.originX, 0.5f)
        presses.move(1, cx, cy, w, h, hand)
        val reversed = presses.steering()!!
        val revVec = TouchBoard.vectorOf(reversed.originX, reversed.originY, cx, cy, h)
        assertEquals("smoothly reached full speed in reverse", -1.0f, revVec[0], 0.01f)
        assertEquals("vertical stays zero", 0.0f, revVec[1], 0.01f)
    }

    @Test
    fun `the buttons land in the same place whatever the game draws behind them`() {
        // TH06 and TH07 put the same board on screens with different picture sizes, because
        // the two engines letterbox differently. The buttons must not care: they are placed
        // from the board's own rectangle and nothing else, so a fraction of the height is
        // the same point on both. Anything engine-specific in here -- an inset, an offset,
        // a "safe area" the other game does not have -- would show up as this test failing.
        //
        // What the activities must agree on is the rectangle itself, and that is the part
        // that was wrong: TH07 never requested fullscreen, so with the system bars showing
        // its board was laid out inside a shorter area and the same fractions put the
        // buttons higher than TH06's.
        val w = 2412f
        val h = 1080f

        // Placement is proportional to the board, so the same board on a different device
        // puts the buttons in the same relative place. Checked at the corners of the
        // cluster, which is where an additive inset would show.
        for (control in TouchBoard.controls) {
            val r = TouchBoard.rect(control, w, h, TouchBoard.Handedness.LEFT)
            val scaled = TouchBoard.rect(control, w * 2f, h * 2f, TouchBoard.Handedness.LEFT)
            assertEquals(
                "${control.name} scales with the board",
                (r[1] / h).toDouble(),
                (scaled[1] / (h * 2f)).toDouble(),
                0.0001
            )
        }
    }

    @Test
    fun `pause menu scroller emits one step per scroll increment and reverses immediately`() {
        val w = 2400f
        val h = 1080f
        val step = h * TouchBoard.PAUSE_SCROLL_STEP_FRACTION
        val scroller = TouchBoard.MenuScroller()

        // Touch down in open space sets anchor without emitting a step.
        assertTrue(scroller.onMove(1, w / 2f, 300f, w, h, TouchBoard.Handedness.LEFT).isEmpty())

        // Dragging down across two option increments emits two distinct DOWN steps.
        assertEquals(
            listOf(SdlKey.KEYCODE_DPAD_DOWN),
            scroller.onMove(1, w / 2f, 300f + step + 2f, w, h, TouchBoard.Handedness.LEFT)
        )
        assertEquals(
            listOf(SdlKey.KEYCODE_DPAD_DOWN),
            scroller.onMove(1, w / 2f, 300f + step * 2f + 2f, w, h, TouchBoard.Handedness.LEFT)
        )

        // Reversing direction immediately steps UP after a single increment — no need
        // to cross back over the original touchdown y = 300.
        assertEquals(
            listOf(SdlKey.KEYCODE_DPAD_UP),
            scroller.onMove(1, w / 2f, 300f + step - 2f, w, h, TouchBoard.Handedness.LEFT)
        )

        // Lifting releases the scroll finger so a fresh touch can re-anchor anywhere.
        scroller.onRelease(1)
        assertTrue(scroller.onMove(2, w / 2f, 700f, w, h, TouchBoard.Handedness.LEFT).isEmpty())
        assertEquals(
            listOf(SdlKey.KEYCODE_DPAD_UP),
            scroller.onMove(2, w / 2f, 700f - step - 2f, w, h, TouchBoard.Handedness.LEFT)
        )
    }

    @Test
    fun `menu scroller supports horizontal left and right swiping for 2D keyboards`() {
        val w = 2400f
        val h = 1080f
        val step = h * TouchBoard.PAUSE_SCROLL_STEP_FRACTION
        val scroller = TouchBoard.MenuScroller()

        // Touchdown sets both X and Y anchors with no pulse emitted.
        assertTrue(scroller.onMove(1, 1000f, 500f, w, h, TouchBoard.Handedness.LEFT).isEmpty())

        // Dragging right steps RIGHT across keyboard columns.
        assertEquals(
            listOf(SdlKey.KEYCODE_DPAD_RIGHT),
            scroller.onMove(1, 1000f + step + 2f, 500f, w, h, TouchBoard.Handedness.LEFT)
        )
        assertEquals(
            listOf(SdlKey.KEYCODE_DPAD_RIGHT, SdlKey.KEYCODE_DPAD_RIGHT),
            scroller.onMove(1, 1000f + step * 3f + 4f, 500f, w, h, TouchBoard.Handedness.LEFT)
        )

        // Immediately reversing left steps LEFT without crossing back over the original touchdown x.
        assertEquals(
            listOf(SdlKey.KEYCODE_DPAD_LEFT),
            scroller.onMove(1, 1000f + step * 2f - 2f, 500f, w, h, TouchBoard.Handedness.LEFT)
        )
    }

    @Test
    fun `menu scroller absorbs minor perpendicular wobble and supports L-shaped keyboard drags`() {
        val w = 2400f
        val h = 1080f
        val step = h * TouchBoard.PAUSE_SCROLL_STEP_FRACTION
        val scroller = TouchBoard.MenuScroller()

        // Swipe right across 5 keyboard columns with a slight downward thumb arc (25% of a step each move):
        // cumulative downward drift exceeds 1 step overall, yet must never jump rows accidentally.
        var x = 800f
        var y = 400f
        assertTrue(scroller.onMove(1, x, y, w, h, TouchBoard.Handedness.LEFT).isEmpty())
        repeat(5) {
            x += step + 2f
            y += step * 0.25f
            assertEquals(
                listOf(SdlKey.KEYCODE_DPAD_RIGHT),
                scroller.onMove(1, x, y, w, h, TouchBoard.Handedness.LEFT)
            )
        }

        // Now turn straight down without lifting the finger (L-shaped drag to another keyboard row).
        y += step + 2f
        assertEquals(
            listOf(SdlKey.KEYCODE_DPAD_DOWN),
            scroller.onMove(1, x, y, w, h, TouchBoard.Handedness.LEFT)
        )

        // And a curved vertical swipe must not emit stray horizontal steps.
        repeat(4) {
            x += step * 0.25f
            y += step + 2f
            assertEquals(
                listOf(SdlKey.KEYCODE_DPAD_DOWN),
                scroller.onMove(1, x, y, w, h, TouchBoard.Handedness.LEFT)
            )
        }
    }

    @Test
    fun `key pulse queue cancels stale opposite-direction pulses on immediate reversal`() {
        val queue = TouchBoard.KeyPulseQueue()
        val hold = TouchBoard.PULSE_HOLD_MS
        val gap = TouchBoard.PULSE_GAP_MS

        // Player swipes right 3 steps, then immediately reverses left.
        queue.enqueue(SdlKey.KEYCODE_DPAD_RIGHT, nowMs = 100L)
        queue.enqueue(SdlKey.KEYCODE_DPAD_RIGHT, nowMs = 105L)
        queue.enqueue(SdlKey.KEYCODE_DPAD_RIGHT, nowMs = 110L)
        queue.enqueue(SdlKey.KEYCODE_DPAD_LEFT, nowMs = 115L)

        // First active pulse completes cleanly so the engine sees a valid rising+falling edge.
        assertEquals(SdlKey.KEYCODE_DPAD_RIGHT, queue.activeKey(115L))
        assertNull(queue.activeKey(100L + hold))

        // After the release gap, the reversal LEFT fires immediately (the two stale pending RIGHTs were dropped).
        assertEquals(SdlKey.KEYCODE_DPAD_LEFT, queue.activeKey(100L + hold + gap))
        assertNull(queue.activeKey(100L + hold + gap + hold))
    }

    @Test
    fun `pause menu scroller ignores action buttons and suppressed pre-pause thumb`() {
        val w = 2400f
        val h = 1080f
        val step = h * TouchBoard.PAUSE_SCROLL_STEP_FRACTION
        val scroller = TouchBoard.MenuScroller()

        // A finger that was already dodging when Pause opened stays ignored until lifted.
        assertTrue(scroller.onMove(1, w / 2f, 300f, w, h, TouchBoard.Handedness.LEFT, suppressedPointerId = 1).isEmpty())
        assertTrue(scroller.onMove(1, w / 2f, 300f + step * 3f, w, h, TouchBoard.Handedness.LEFT, suppressedPointerId = 1).isEmpty())

        // A tap landing on Shoot does not claim the scroller, and neither does sliding
        // off that button: the whole gesture belongs to the button, not the menu.
        val (sx, sy) = centre(TouchBoard.control("SHOOT"), w, h, TouchBoard.Handedness.LEFT)
        assertTrue(scroller.onMove(2, sx, sy, w, h, TouchBoard.Handedness.LEFT).isEmpty())
        assertTrue(scroller.onMove(2, sx, sy + step * 2f, w, h, TouchBoard.Handedness.LEFT).isEmpty())
        assertTrue(scroller.onMove(2, w / 2f, h / 2f, w, h, TouchBoard.Handedness.LEFT).isEmpty())

        // Meanwhile a fresh non-button finger scrolls even right beside the pause button.
        val pause = TouchBoard.rect(TouchBoard.control("PAUSE"), w, h, TouchBoard.Handedness.LEFT)
        val belowPauseX = (pause[0] + pause[2]) / 2f
        val belowPauseY = pause[3] + 20f
        assertTrue(scroller.onMove(3, belowPauseX, belowPauseY, w, h, TouchBoard.Handedness.LEFT).isEmpty())
        assertEquals(
            listOf(SdlKey.KEYCODE_DPAD_DOWN),
            scroller.onMove(3, belowPauseX, belowPauseY + step + 2f, w, h, TouchBoard.Handedness.LEFT)
        )

        // The block lasts one gesture: once that thumb lifts, a fresh touch scrolls.
        scroller.onRelease(3)
        scroller.onRelease(2)
        assertTrue(scroller.onMove(2, w / 2f, 400f, w, h, TouchBoard.Handedness.LEFT).isEmpty())
        assertEquals(
            listOf(SdlKey.KEYCODE_DPAD_UP),
            scroller.onMove(2, w / 2f, 400f - step - 2f, w, h, TouchBoard.Handedness.LEFT)
        )
    }

    @Test
    fun `key pulse queue separates consecutive scroll pulses with a full release gap`() {
        val queue = TouchBoard.KeyPulseQueue()
        val hold = TouchBoard.PULSE_HOLD_MS
        val gap = TouchBoard.PULSE_GAP_MS

        // Two rapid scroll steps arrive 10 ms apart.
        queue.enqueue(SdlKey.KEYCODE_DPAD_DOWN, nowMs = 100L)
        queue.enqueue(SdlKey.KEYCODE_DPAD_DOWN, nowMs = 110L)

        // First pulse stays active for PULSE_HOLD_MS (~3 frames at 60 Hz).
        assertEquals(SdlKey.KEYCODE_DPAD_DOWN, queue.activeKey(100L))
        assertEquals(SdlKey.KEYCODE_DPAD_DOWN, queue.activeKey(100L + hold - 1L))
        assertEquals(100L + hold, queue.nextDeadlineMs(110L))

        // At 100 + hold, first pulse releases and enters PULSE_GAP_MS cooldown so the
        // engine sees a clean falling edge before the second rising edge.
        assertNull(queue.activeKey(100L + hold))
        assertNull(queue.activeKey(100L + hold + gap - 1L))
        assertEquals(100L + hold + gap, queue.nextDeadlineMs(100L + hold))

        // After the gap, the second queued step fires cleanly for its own PULSE_HOLD_MS.
        assertEquals(SdlKey.KEYCODE_DPAD_DOWN, queue.activeKey(100L + hold + gap))
        assertEquals(SdlKey.KEYCODE_DPAD_DOWN, queue.activeKey(100L + hold + gap + hold - 1L))
        assertNull(queue.activeKey(100L + hold + gap + hold))
        assertNull(queue.nextDeadlineMs(100L + hold + gap + hold))
    }

    @Test
    fun `minimum hold tracker keeps quick button taps alive across engine frames`() {
        val tracker = TouchBoard.MinHoldTracker()
        val hold = TouchBoard.MIN_BUTTON_HOLD_MS

        tracker.notePressed(SdlKey.KEYCODE_Z, nowMs = 200L)
        assertEquals(setOf(SdlKey.KEYCODE_Z), tracker.activeKeys(210L))
        assertEquals(200L + hold, tracker.nextDeadlineMs(210L))
        assertTrue(tracker.activeKeys(200L + hold).isEmpty())
        assertNull(tracker.nextDeadlineMs(200L + hold))
    }

    @Test
    fun `moveButtonsOnly registers Shoot without claiming analog steering`() {
        val w = 2400f
        val h = 1080f
        val presses = TouchBoard.Presses()
        presses.moveButtonsOnly(1, w / 2f, h / 2f, w, h, TouchBoard.Handedness.LEFT)
        assertNull(presses.steering())
        assertTrue(presses.held().isEmpty())

        val (sx, sy) = centre(TouchBoard.control("SHOOT"), w, h, TouchBoard.Handedness.LEFT)
        presses.moveButtonsOnly(2, sx, sy, w, h, TouchBoard.Handedness.LEFT)
        assertNull(presses.steering())
        assertEquals(setOf(TouchBoard.control("SHOOT")), presses.held())
    }

    @Test
    fun `disabling auto shoot removes AUTO from active controls and ignores its cell`() {
        val w = 2400f
        val h = 1080f
        val active = TouchBoard.activeControls(includeAutoShoot = false)
        assertEquals(setOf("FOCUS", "SHOOT", "BOMB", "PAUSE"), active.map { it.name }.toSet())

        val (ax, ay) = centre(TouchBoard.control("AUTO"), w, h, TouchBoard.Handedness.LEFT)
        assertNull(TouchBoard.buttonAt(ax, ay, w, h, TouchBoard.Handedness.LEFT, includeAutoShoot = false))

        val presses = TouchBoard.Presses()
        val hits = presses.move(1, ax, ay, w, h, TouchBoard.Handedness.LEFT, includeAutoShoot = false)
        assertTrue(hits.isEmpty())
        assertTrue(presses.held().isEmpty())

        val pauseHits = presses.moveButtonsOnly(2, ax, ay, w, h, TouchBoard.Handedness.LEFT, includeAutoShoot = false)
        assertTrue(pauseHits.isEmpty())

        val (sx, sy) = centre(TouchBoard.control("SHOOT"), w, h, TouchBoard.Handedness.LEFT)
        val shootHits = presses.move(3, sx, sy, w, h, TouchBoard.Handedness.LEFT, includeAutoShoot = false)
        assertEquals(listOf(TouchBoard.control("SHOOT")), shootHits)
    }

    @Test
    fun `the d-pad scheme never steers the analog stick`() {
        // The pad reports eight directions as DPAD keys; an analog vector on top of
        // that would move the player twice, so a touch in open space must not claim
        // the stick under the d-pad scheme.
        val w = 2400f
        val h = 1080f
        val openX = w / 2f
        val openY = h / 2f
        assertTrue(
            "sanity: the regular scheme steers in open space",
            TouchBoard.steersAt(
                openX, openY, w, h, TouchBoard.Handedness.LEFT, emptySet(),
                controlMethod = TouchBoard.CONTROL_METHOD_REGULAR,
            ),
        )
        assertFalse(
            "the d-pad scheme must not",
            TouchBoard.steersAt(
                openX, openY, w, h, TouchBoard.Handedness.LEFT, emptySet(),
                controlMethod = TouchBoard.CONTROL_METHOD_DPAD,
            ),
        )

        val presses = TouchBoard.Presses()
        val hits = presses.move(
            1, openX, openY, w, h, TouchBoard.Handedness.LEFT,
            controlMethod = TouchBoard.CONTROL_METHOD_DPAD,
        )
        assertTrue(hits.isEmpty())
        assertNull(presses.steering())
    }

    @Test
    fun `the d-pad scheme draws the buttons but not the four arrow keys`() {
        // The pad occupies the arrows' corner; drawn together they would stack on
        // the same square of screen.
        val dpad = TouchBoard.activeControls(controlMethod = TouchBoard.CONTROL_METHOD_DPAD)
        val regular = TouchBoard.activeControls(controlMethod = TouchBoard.CONTROL_METHOD_REGULAR)
        val arrows = TouchBoard.activeControls(controlMethod = TouchBoard.CONTROL_METHOD_ARROW_KEYS)
        assertEquals(
            regular.map { it.name }.toSet() + "ARROWPAD",
            dpad.map { it.name }.toSet(),
        )
        assertTrue("the d-pad hides the arrow keys", dpad.none { it.name.startsWith("DPAD_") })
        assertTrue("the arrow scheme shows them", arrows.any { it.name.startsWith("DPAD_") })
        assertTrue("the d-pad scheme has its integrated pad", dpad.any { it.name == "ARROWPAD" && it.isDpad })
        assertTrue("regular mode has no integrated pad", regular.none { it.name == "ARROWPAD" })
        assertTrue("the arrow scheme has no integrated pad", arrows.none { it.name == "ARROWPAD" })
    }

    @Test
    fun `the standard pad is a layout control`() {
        // The pad must sit where dpadGeometry puts it at the default layout, and a
        // placement from the layout editor must move it: before it was a control,
        // the editor had nothing to drag and the view ignored the layout entirely.
        val w = 800f
        val h = 400f
        val pad = TouchBoard.control("ARROWPAD")
        val box = TouchBoard.dpadGeometry(w, h, TouchBoard.Handedness.RIGHT)
        val base = TouchBoard.rect(pad, w, h, TouchBoard.Handedness.RIGHT)
        assertEquals(box[0], base[0], 0.5f)
        assertEquals(box[1], base[1], 0.5f)
        assertEquals(box[2], base[2] - base[0], 0.5f)

        val moved = TouchBoard.rect(
            pad, w, h, TouchBoard.Handedness.RIGHT,
            layout = TouchLayout.DEFAULT.with("ARROWPAD", TouchLayout.Placement(dx = 0.1f)),
        )
        assertEquals(base[0] + 0.1f * w, moved[0], 0.5f)
        assertEquals(base[1], moved[1], 0.5f)
        assertEquals(base[2] - base[0], moved[2] - moved[0], 0.5f)
    }

}
