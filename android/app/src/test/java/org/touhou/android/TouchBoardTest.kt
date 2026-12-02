package org.touhou.android

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pins the on-screen controls to the input the TH06 engine actually reads.
 *
 * Every assertion here corresponds to a line of the engine, because a wrong key
 * here is invisible: the game simply ignores it and the player sees a title screen
 * that will not start, which is the bug this whole file exists to prevent.
 */
class TouchBoardTest {

    @Test
    fun `the d-pad uses the keys the engine polls for directions`() {
        // Controller::GetInput maps SDL_SCANCODE_UP/DOWN/LEFT/RIGHT, which come from
        // these Android key codes through SDL2's Android_Keycodes table.
        assertEquals(listOf(SdlKey.KEYCODE_DPAD_UP), TouchBoard.keysFor(TouchBoard.control("UP")))
        assertEquals(listOf(SdlKey.KEYCODE_DPAD_DOWN), TouchBoard.keysFor(TouchBoard.control("DOWN")))
        assertEquals(listOf(SdlKey.KEYCODE_DPAD_LEFT), TouchBoard.keysFor(TouchBoard.control("LEFT")))
        assertEquals(listOf(SdlKey.KEYCODE_DPAD_RIGHT), TouchBoard.keysFor(TouchBoard.control("RIGHT")))
    }

    @Test
    fun `A starts the game on the title screen and shoots in play`() {
        // The engine reads Return as TH_BUTTON_ENTER and Z as TH_BUTTON_SHOOT. One
        // button has to mean both, because the title screen has no other control.
        val keys = TouchBoard.keysFor(TouchBoard.control("SHOOT"))
        assertTrue(SdlKey.KEYCODE_BUTTON_A in keys)
        assertTrue(SdlKey.KEYCODE_Z in keys)
    }

    @Test
    fun `B is the bomb in play and back in the menus`() {
        // TH_BUTTON_BOMB, and half of TH_BUTTON_RETURNMENU.
        val keys = TouchBoard.keysFor(TouchBoard.control("BOMB"))
        assertTrue(SdlKey.KEYCODE_BUTTON_B in keys)
        assertTrue(SdlKey.KEYCODE_X in keys)
    }

    @Test
    fun `focus and pause are the engine's own keys`() {
        // TH_BUTTON_FOCUS is Shift; TH_BUTTON_MENU is Escape.
        assertTrue(SdlKey.KEYCODE_SHIFT_LEFT in TouchBoard.keysFor(TouchBoard.control("FOCUS")))
        assertEquals(listOf(SdlKey.KEYCODE_ESCAPE), TouchBoard.keysFor(TouchBoard.control("PAUSE")))
    }

    @Test
    fun `no control presses a key another control needs`() {
        // Overlapping keys would make one button do two things at once: escaping
        // to the pause menu by tapping A is the failure this guards.
        val seen = mutableMapOf<SdlKey, TouchBoard.Control>()
        for (control in TouchBoard.controls) {
            for (key in TouchBoard.keysFor(control)) {
                val previous = seen.put(key, control)
                // assertNull, not assertEquals(null, ...): the latter has no
                // unambiguous overload for a nullable type in Kotlin.
                assertNull("$key is pressed by both ${previous?.name} and ${control.name}", previous)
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
    fun `no two controls overlap on any screen shape`() {
        // Two controls on the same pixels means a tap does two things at once, and
        // one of them is always wrong: this is the difference between a playable
        // game and an unresponsive one, so every aspect ratio the app supports is
        // checked, not just the reported phone.
        val shapes = listOf(640f to 480f, 2412f to 1080f, 1080f to 2412f, 1200f to 900f, 320f to 240f)
        for ((width, height) in shapes) {
            val rects = TouchBoard.controls.map { it.name to TouchBoard.rect(it, width, height) }
            for (i in rects.indices) {
                for (j in i + 1 until rects.size) {
                    val (nameA, a) = rects[i]
                    val (nameB, b) = rects[j]
                    val overlaps = a[0] < b[2] && b[0] < a[2] && a[1] < b[3] && b[1] < a[3]
                    assertFalse("$nameA overlaps $nameB on ${width}x$height", overlaps)
                }
            }
        }
    }

    @Test
    fun `every control fits inside the board on any screen shape`() {
        val shapes = listOf(640f to 480f, 2412f to 1080f, 1080f to 2412f, 1200f to 900f, 320f to 240f)
        for ((width, height) in shapes) {
            for (control in TouchBoard.controls) {
                val r = TouchBoard.rect(control, width, height)
                assertTrue("${control.name} starts outside a ${width}x$height board", r[0] >= 0f && r[1] >= 0f)
                assertTrue("${control.name} runs past a ${width}x$height board", r[2] <= width && r[3] <= height)
                assertTrue("${control.name} has no area on a ${width}x$height board", r[2] > r[0] && r[3] > r[1])
            }
        }
    }

    @Test
    fun `the two pads leave the middle of the screen free`() {
        // The game is drawn behind the controls. If the board covered the centre, the
        // player would be aiming through their own thumbs.
        val width = 2412f
        val height = 1080f
        val centre = TouchBoard.controls.none { TouchBoard.hitTest(it, width / 2f, height / 2f, width, height) }
        assertTrue("the centre of the screen must stay clear for the game", centre)
    }

    @Test
    fun `the android key codes are the documented ones`() {
        // Pinned as literals: they are Android API constants, and a typo here would
        // silently press some other key the engine ignores.
        assertEquals(Integer.valueOf(96), Integer.valueOf(SdlKey.KEYCODE_BUTTON_A.androidKeyCode))
        assertEquals(Integer.valueOf(97), Integer.valueOf(SdlKey.KEYCODE_BUTTON_B.androidKeyCode))
        assertEquals(Integer.valueOf(102), Integer.valueOf(SdlKey.KEYCODE_BUTTON_L1.androidKeyCode))
        assertEquals(Integer.valueOf(19), Integer.valueOf(SdlKey.KEYCODE_DPAD_UP.androidKeyCode))
        assertEquals(Integer.valueOf(20), Integer.valueOf(SdlKey.KEYCODE_DPAD_DOWN.androidKeyCode))
        assertEquals(Integer.valueOf(21), Integer.valueOf(SdlKey.KEYCODE_DPAD_LEFT.androidKeyCode))
        assertEquals(Integer.valueOf(22), Integer.valueOf(SdlKey.KEYCODE_DPAD_RIGHT.androidKeyCode))
        assertEquals(Integer.valueOf(54), Integer.valueOf(SdlKey.KEYCODE_Z.androidKeyCode))
        assertEquals(Integer.valueOf(52), Integer.valueOf(SdlKey.KEYCODE_X.androidKeyCode))
        assertEquals(Integer.valueOf(59), Integer.valueOf(SdlKey.KEYCODE_SHIFT_LEFT.androidKeyCode))
        assertEquals(Integer.valueOf(111), Integer.valueOf(SdlKey.KEYCODE_ESCAPE.androidKeyCode))
    }

    @Test
    fun `a tap inside a control hits it and a tap outside does not`() {
        val up = TouchBoard.control("UP")
        val w = 1000f
        val h = 1000f
        val r = TouchBoard.rect(up, w, h)
        assertTrue(TouchBoard.hitTest(up, (r[0] + r[2]) / 2f, (r[1] + r[3]) / 2f, w, h))
        assertFalse(TouchBoard.hitTest(up, 900f, 100f, w, h))
        // The exact right edge belongs to whatever starts there, never to both.
        assertFalse(TouchBoard.hitTest(up, r[2], (r[1] + r[3]) / 2f, w, h))
    }

    @Test
    fun `two fingers hold two controls at once`() {
        // Holding a direction while shooting is the commonest input in the game; a
        // single-pointer model would drop the movement.
        val w = 2000f
        val h = 1000f
        val presses = TouchBoard.Presses()
        val up = TouchBoard.rect(TouchBoard.control("UP"), w, h)
        val shoot = TouchBoard.rect(TouchBoard.control("SHOOT"), w, h)
        presses.move(pointerId = 1, x = (up[0] + up[2]) / 2f, y = (up[1] + up[3]) / 2f, width = w, height = h)
        presses.move(pointerId = 2, x = (shoot[0] + shoot[2]) / 2f, y = (shoot[1] + shoot[3]) / 2f, width = w, height = h)
        val held = presses.held()
        assertTrue(TouchBoard.control("UP") in held)
        assertTrue(TouchBoard.control("SHOOT") in held)
    }

    @Test
    fun `lifting a finger releases only that finger`() {
        val w = 2000f
        val h = 1000f
        val presses = TouchBoard.Presses()
        val up = TouchBoard.rect(TouchBoard.control("UP"), w, h)
        val pause = TouchBoard.rect(TouchBoard.control("PAUSE"), w, h)
        presses.move(1, (up[0] + up[2]) / 2f, (up[1] + up[3]) / 2f, w, h)
        presses.move(2, (pause[0] + pause[2]) / 2f, (pause[1] + pause[3]) / 2f, w, h)
        assertEquals(Integer.valueOf(2), Integer.valueOf(presses.held().size))
        presses.release(1)
        assertFalse(TouchBoard.control("UP") in presses.held())
        assertTrue(presses.held().isNotEmpty())
        presses.clear()
        assertTrue(presses.held().isEmpty())
    }

    @Test
    fun `a finger that leaves the board holds nothing`() {
        val w = 2000f
        val h = 1000f
        val presses = TouchBoard.Presses()
        val up = TouchBoard.rect(TouchBoard.control("UP"), w, h)
        presses.move(1, (up[0] + up[2]) / 2f, (up[1] + up[3]) / 2f, w, h)
        assertTrue(presses.held().isNotEmpty())
        // Dragged into the gap between the pads.
        presses.move(1, w / 2f, h / 2f, w, h)
        assertTrue(presses.held().isEmpty())
    }
}
