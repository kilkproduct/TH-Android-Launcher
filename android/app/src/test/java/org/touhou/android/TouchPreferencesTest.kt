package org.touhou.android

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The handedness setting, which spans three files: the launcher writes it, the game
 * activity reads it, and neither shares an object with the other.
 *
 * The bug this guards is quiet. If the value written and the value read disagree, the
 * switch flips, the choice is stored, and the game never moves the buttons -- which
 * reads as "the setting does nothing" rather than as a bug.
 */
class TouchPreferencesTest {

    @Test
    fun `what is written is what is read back`() {
        assertEquals(TouchPreferences.LEFT, TouchPreferences.valueFor(leftHanded = true))
        assertEquals(TouchPreferences.RIGHT, TouchPreferences.valueFor(leftHanded = false))
        assertTrue(TouchPreferences.isLeftHanded(TouchPreferences.valueFor(leftHanded = true)))
        assertFalse(TouchPreferences.isLeftHanded(TouchPreferences.valueFor(leftHanded = false)))
    }

    @Test
    fun `a first launch is left handed`() {
        // Left is the board this app ships with, so a player who has never opened the
        // setting must get it. This is the opposite of what it used to be, and the
        // change is deliberate: the buttons used to arrive on the right.
        assertTrue(TouchPreferences.isLeftHanded(null))
        assertTrue(TouchPreferences.isLeftHanded(""))
    }

    @Test
    fun `the arrow pad side is stored and read back, and unset means automatic`() {
        // The pad is on the side opposite the buttons unless the player says otherwise,
        // so "unset" has to survive the round trip as null -- not as a default side that
        // would silently ignore a right-handed player's buttons.
        assertNull(TouchPreferences.arrowPadSideOf(null))
        assertNull(TouchPreferences.arrowPadSideOf(""))
        assertEquals(TouchBoard.Handedness.LEFT, TouchPreferences.arrowPadSideOf(TouchPreferences.LEFT))
        assertEquals(TouchBoard.Handedness.RIGHT, TouchPreferences.arrowPadSideOf(TouchPreferences.RIGHT))
        // Whatever is written is what is read back, for both sides.
        for (side in TouchBoard.Handedness.values()) {
            assertEquals(side, TouchPreferences.arrowPadSideOf(TouchPreferences.arrowPadSideValue(side)))
        }
        assertNull(TouchPreferences.arrowPadSideValue(null))
        // A value from a build with a different word is not a side.
        assertNull(TouchPreferences.arrowPadSideOf("LEFT"))
        assertNull(TouchPreferences.arrowPadSideOf("centre"))
    }

    @Test
    fun `an unrecognised value falls back to left handed rather than failing`() {
        // Stored values outlive the code that wrote them. A phone that upgrades from a
        // build with a different word must still get a usable board -- and the default
        // board is the left one.
        assertTrue(TouchPreferences.isLeftHanded("LEFT"))
        assertTrue(TouchPreferences.isLeftHanded("true"))
        assertTrue(TouchPreferences.isLeftHanded("la gauche"))

        // Only the value this build actually writes moves the buttons.
        assertFalse(TouchPreferences.isLeftHanded(TouchPreferences.RIGHT))
    }

    @Test
    fun `the stored keys are the ones the launcher uses`() {
        // Both settings live in the same preferences file, so these names matter: the
        // launcher writes this exact key and the game activity reads this exact key.
        assertEquals("touch_handedness", TouchPreferences.HANDEDNESS)
        assertEquals("launcher_preferences", TouchPreferences.FILE)
    }
}
