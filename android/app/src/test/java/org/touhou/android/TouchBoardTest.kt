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
    fun `the d-pad is the four arrow keys the engine polls`() {
        assertEquals(listOf(SdlKey.KEYCODE_DPAD_UP), TouchBoard.Direction.UP.keys)
        assertEquals(listOf(SdlKey.KEYCODE_DPAD_DOWN), TouchBoard.Direction.DOWN.keys)
        assertEquals(listOf(SdlKey.KEYCODE_DPAD_LEFT), TouchBoard.Direction.LEFT.keys)
        assertEquals(listOf(SdlKey.KEYCODE_DPAD_RIGHT), TouchBoard.Direction.RIGHT.keys)
        assertTrue(TouchBoard.Direction.NONE.keys.isEmpty())
    }

    @Test
    fun `S starts the game on the title screen and shoots in play`() {
        // RETURNMENU is MENU|BOMB and X is BOMB, so X confirms on any screen that offers
        // a menu button -- on the title screen that is what starts a game. Z is SHOOT,
        // which SELECTMENU (ENTER|SHOOT) needs. One button, both jobs.
        val keys = TouchBoard.keysFor(TouchBoard.control("SHOOT"))
        assertTrue("S must confirm: TH_BUTTON_RETURNMENU needs BOMB", SdlKey.KEYCODE_X in keys)
        assertTrue("S must shoot: TH_BUTTON_SHOOT", SdlKey.KEYCODE_Z in keys)
        assertTrue("the SDL_S key is also TH_BUTTON_SHOOT", SdlKey.KEYCODE_S in keys)
    }

    @Test
    fun `B is the bomb in play and back in the menus`() {
        assertTrue(SdlKey.KEYCODE_BUTTON_B in TouchBoard.keysFor(TouchBoard.control("BOMB")))
        assertTrue(SdlKey.KEYCODE_X in TouchBoard.keysFor(TouchBoard.control("BOMB")))
    }

    @Test
    fun `focus and pause are the engine's own keys`() {
        // TH_BUTTON_FOCUS is Shift; TH_BUTTON_MENU is Escape.
        assertTrue(SdlKey.KEYCODE_SHIFT_LEFT in TouchBoard.keysFor(TouchBoard.control("FOCUS")))
        assertEquals(listOf(SdlKey.KEYCODE_ESCAPE), TouchBoard.keysFor(TouchBoard.control("PAUSE")))
    }

    @Test
    fun `only S and A share a key`() {
        // Every other pair must be disjoint, or one tap would do two things.
        val seen = mutableMapOf<SdlKey, String>()
        for (control in TouchBoard.controls) {
            for (key in TouchBoard.keysFor(control)) {
                val previous = seen.put(key, control.name)
                if (previous != null) {
                    val allowed = (previous == "SHOOT" && control.name == "AUTO") ||
                        (previous == "AUTO" && control.name == "SHOOT")
                    assertTrue("$key is pressed by both $previous and ${control.name}", allowed)
                }
            }
        }
    }

    @Test
    fun `every control is reachable and has a label`() {
        for (control in TouchBoard.controls) {
            assertTrue("${control.name} has no label", control.label.isNotBlank())
            assertTrue("${control.name} presses no key", TouchBoard.keysFor(control).isNotEmpty())
        }
    }

    @Test
    fun `left handed mode mirrors every button to the other side`() {
        // The joystick is the whole screen either way; only the buttons move. They are
        // mirrored rather than slid, so each button keeps the same distance from the
        // screen edge it is anchored to: S, which is held for a whole stage, stays under
        // the thumb instead of ending up at arm's length.
        val w = 2412f
        val h = 1080f
        for (control in TouchBoard.controls) {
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
        for ((width, height) in shapes) {
            for (hand in TouchBoard.Handedness.values()) {
                val rects = TouchBoard.controls.map { it.name to TouchBoard.rect(it, width, height, hand) }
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
                    assertTrue("$name is only ${share * 100}% of the short side on ${width}x$height", share >= 0.15f)
                }
            }
        }
        // On the reference phone the smallest of them is 105dp across.
        val h = 1080f
        val focus = TouchBoard.rect(TouchBoard.control("FOCUS"), 2412f, h, TouchBoard.Handedness.RIGHT)
        val smallest = minOf(focus[2] - focus[0], focus[3] - focus[1])
        val dpPerPx = 393f / h
        assertTrue("FOCUS is ${smallest * dpPerPx} dp on a 393dp-tall screen", smallest * dpPerPx >= 96f)
    }

    @Test
    fun `the joystick covers the screen so a thumb can steer from anywhere`() {
        val w = 2412f
        val h = 1080f
        val points = listOf(
            60f to 60f, w - 60f to 60f, w / 2f to h / 2f, 60f to h - 60f, w - 60f to h - 60f,
            w / 2f to 40f, w / 2f to h - 40f, w / 4f to h / 2f, w * 3f / 4f to h / 3f,
        )
        for ((x, y) in points) {
            assertTrue(
                "a touch at ($x, $y) must steer",
                TouchBoard.steersAt(x, y, w, h, TouchBoard.Handedness.RIGHT, emptySet())
            )
        }
    }

    @Test
    fun `buttons win over the joystick where they are`() {
        val w = 2412f
        val h = 1080f
        for (control in TouchBoard.controls) {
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
}
