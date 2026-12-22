package org.touhou.android

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pins the contract between the layout editor and the board.
 *
 * What a player drags has to be what the game draws and what a finger hits, so the
 * same [TouchLayout] goes into the geometry, the hit test and the dead zone. These
 * tests also pin the property that makes the feature safe to ship: the default layout
 * is *exactly* the old layout, so a player who never opens the editor sees no change.
 */
class TouchLayoutTest {

    private val shapes = listOf(2412f to 1080f, 1200f to 900f, 1080f to 2412f)

    @Test
    fun `the default layout is the shipped layout to the pixel`() {
        for ((w, h) in shapes) {
            for (hand in TouchBoard.Handedness.values()) {
                for (control in TouchBoard.controls) {
                    val plain = TouchBoard.rect(control, w, h, hand)
                    val withDefault = TouchBoard.rect(control, w, h, hand, layout = TouchLayout.DEFAULT)
                    assertEquals(control.name, plain[0].toDouble(), withDefault[0].toDouble(), 0.001)
                    assertEquals(control.name, plain[3].toDouble(), withDefault[3].toDouble(), 0.001)
                }
            }
        }
        assertTrue(TouchLayout.DEFAULT.isDefault)
        assertEquals("", TouchLayout.DEFAULT.serialize())
        assertEquals(TouchLayout.DEFAULT, TouchLayout.parse(""))
        assertEquals(TouchLayout.DEFAULT, TouchLayout.parse(null))
    }

    @Test
    fun `a changed button keeps its size and moves where the player put it`() {
        val w = 2412f
        val h = 1080f
        val shoot = TouchBoard.control("SHOOT")
        val base = TouchBoard.rect(shoot, w, h, TouchBoard.Handedness.LEFT)
        val layout = TouchLayout.DEFAULT.with("SHOOT", TouchLayout.Placement(dx = 0.10f, dy = -0.10f, scale = 1.2f))
        val moved = TouchBoard.rect(shoot, w, h, TouchBoard.Handedness.LEFT, layout = layout)

        // The centre moves by the offset; the left/top edge also moves by half the
        // growth, because the button is scaled about its own centre.
        val baseDiameter = base[2] - base[0]
        val growth = (baseDiameter * 1.2f - baseDiameter) / 2f
        assertEquals(
            "moved right by a tenth of the board",
            (base[0] + w * 0.10f - growth).toDouble(),
            moved[0].toDouble(),
            1.0
        )
        assertEquals(
            "moved up by a tenth of the board",
            (base[1] - h * 0.10f - growth).toDouble(),
            moved[1].toDouble(),
            1.0
        )
        assertEquals("scaled by 1.2", ((base[2] - base[0]) * 1.2f).toDouble(), (moved[2] - moved[0]).toDouble(), 1.0)
    }

    @Test
    fun `a dragged button stays on the board and stays pressable`() {
        for ((w, h) in shapes) {
            for (name in listOf("SHOOT", "FOCUS", "PAUSE", "DPAD_UP")) {
                val control = TouchBoard.control(name)
                for (placement in listOf(
                    TouchLayout.Placement(dx = 5f, dy = 5f),
                    TouchLayout.Placement(dx = -5f, dy = -5f),
                    TouchLayout.Placement(scale = 0.01f),
                    TouchLayout.Placement(scale = 100f),
                )) {
                    // sanitised() is what the editor and the parser both go through.
                    val layout = TouchLayout.DEFAULT.with(name, placement)
                    val r = TouchBoard.rect(control, w, h, TouchBoard.Handedness.LEFT, layout = layout)
                    assertTrue("$name left the board on ${w}x$h at $placement", r[0] >= 0f && r[1] >= 0f)
                    assertTrue("$name overran the board on ${w}x$h at $placement", r[2] <= w && r[3] <= h)
                    val diameter = minOf(r[2] - r[0], r[3] - r[1])
                    assertTrue(
                        "$name shrank to $diameter px on ${w}x$h at $placement",
                        diameter >= minOf(w, h) * TouchLayout.MIN_DIAMETER_FRACTION - 0.5f
                    )
                }
            }
        }
    }

    @Test
    fun `a hidden button is gone from the board entirely`() {
        val layout = TouchLayout.DEFAULT.with("AUTO", TouchLayout.Placement(visible = false))
        val shown = TouchBoard.activeControls(layout = layout).map { it.name }
        assertFalse("AUTO must not be drawn or hit", shown.contains("AUTO"))
        assertTrue(shown.contains("SHOOT"))
        // Arrow-key mode keeps its pad, and hiding works there too.
        val arrow = TouchLayout.DEFAULT.with("DPAD_DOWN", TouchLayout.Placement(visible = false))
        val shownArrows = TouchBoard.activeControls(
            controlMethod = TouchBoard.CONTROL_METHOD_ARROW_KEYS,
            layout = arrow,
        ).map { it.name }
        assertFalse(shownArrows.contains("DPAD_DOWN"))
        assertTrue(shownArrows.contains("DPAD_UP"))
        // A hidden button also stops carving a dead zone out of the stick.
        val pause = TouchLayout.DEFAULT.with("PAUSE", TouchLayout.Placement(visible = false))
        val w = 2412f
        val h = 1080f
        val pauseRect = TouchBoard.rect(TouchBoard.control("PAUSE"), w, h, TouchBoard.Handedness.RIGHT)
        assertFalse(
            "a hidden pause button must not own its corner",
            TouchBoard.inDeadZone(pauseRect[2] + 2f, pauseRect[1] + 2f, w, h, TouchBoard.Handedness.RIGHT, layout = pause)
        )
        assertTrue(
            "a shown pause button still does",
            TouchBoard.inDeadZone(pauseRect[2] + 2f, pauseRect[1] + 2f, w, h, TouchBoard.Handedness.RIGHT)
        )
    }

    @Test
    fun `a layout survives being stored and read back`() {
        val layout = TouchLayout.DEFAULT
            .with("SHOOT", TouchLayout.Placement(dx = 0.012f, dy = -0.034f, scale = 1.25f, opacity = 0.6f))
            .with("FOCUS", TouchLayout.Placement(visible = false))
            .with("DPAD_LEFT", TouchLayout.Placement(dx = -0.05f, dy = 0.02f))
        val stored = layout.serialize()
        assertTrue("stored: $stored", stored.contains("SHOOT,0.012,-0.034,1.25,0.6,1"))
        assertTrue("stored: $stored", stored.contains("FOCUS,0,0,1,1,0"))
        val parsed = TouchLayout.parse(stored)
        assertEquals(layout, parsed)
        assertEquals(0.6f, parsed.placementOf("SHOOT").opacity, 0.0001f)
        assertFalse(parsed.isVisible("FOCUS"))
        assertEquals(listOf("SHOOT", "FOCUS", "DPAD_LEFT"), parsed.changedNames())
    }

    @Test
    fun `nonsense in the settings file is ignored rather than fatal`() {
        // A stored layout is a settings value: a build change, a truncated write or a
        // hand-edited file must cost the player their customisations, not the launch.
        assertEquals(TouchLayout.DEFAULT, TouchLayout.parse("garbage"))
        assertEquals(TouchLayout.DEFAULT, TouchLayout.parse("SHOOT,1,2,3"))
        assertEquals(TouchLayout.DEFAULT, TouchLayout.parse("SHOOT,a,b,c,d,e"))
        assertEquals(TouchLayout.DEFAULT, TouchLayout.parse("NOSUCHBUTTON,0.1,0,1,1,1"))
        val mixed = TouchLayout.parse("NOSUCHBUTTON,0.1,0,1,1,1;SHOOT,0.01,0,1,1,1")
        assertEquals(listOf("SHOOT"), mixed.changedNames())
        // Absurd numbers are clamped, not obeyed.
        val clamped = TouchLayout.parse("SHOOT,9,9,99,99,1")
        assertEquals(0.5f, clamped.placementOf("SHOOT").dx, 0.0001f)
        assertEquals(TouchLayout.MAX_SCALE, clamped.placementOf("SHOOT").scale, 0.0001f)
        assertEquals(1f, clamped.placementOf("SHOOT").opacity, 0.0001f)
    }

    @Test
    fun `the TH075 board's names store and read back like any other button`() {
        // The pad and the six fighter buttons are layout controls too: the editor
        // moves them, the settings file carries them, and the shared board's names
        // keep their order ahead of them.
        val layout = TouchLayout.DEFAULT
            .with("DPAD", TouchLayout.Placement(dx = 0.05f, dy = -0.02f, scale = 1.2f))
            .with("Z", TouchLayout.Placement(visible = false))
            .with("SHOOT", TouchLayout.Placement(dx = 0.01f))
        val stored = layout.serialize()
        assertTrue("stored: $stored", stored.contains("DPAD,0.05,-0.02,1.2,1,1"))
        assertTrue("stored: $stored", stored.contains("Z,0,0,1,1,0"))
        val parsed = TouchLayout.parse(stored)
        assertEquals(layout, parsed)
        assertEquals(listOf("SHOOT", "Z", "DPAD"), parsed.changedNames())
    }

    @Test
    fun `resetting a button removes it from the stored layout`() {
        val moved = TouchLayout.DEFAULT.with("BOMB", TouchLayout.Placement(dx = 0.1f))
        assertFalse(moved.isDefault)
        val reset = moved.with("BOMB", TouchLayout.Placement())
        assertTrue("resetting the only change must give the default back", reset.isDefault)
        assertEquals("", reset.serialize())
    }
}
