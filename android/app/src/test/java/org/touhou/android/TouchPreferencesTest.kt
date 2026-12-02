package org.touhou.android

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
    fun `a first launch is right handed`() {
        // No stored value at all: the setting must not default to left, because that
        // would move every existing player's buttons the first time they update.
        assertFalse(TouchPreferences.isLeftHanded(null))
        assertFalse(TouchPreferences.isLeftHanded(""))
    }

    @Test
    fun `an unrecognised value falls back to right handed rather than failing`() {
        // Stored values outlive the code that wrote them. A phone that upgrades from a
        // build with a different word must still get a usable board.
        assertFalse(TouchPreferences.isLeftHanded("LEFT"))
        assertFalse(TouchPreferences.isLeftHanded("true"))
        assertFalse(TouchPreferences.isLeftHanded("la gauche"))
    }

    @Test
    fun `the stored keys are the ones the launcher uses`() {
        // Both settings live in the same preferences file, so these names matter: the
        // launcher writes this exact key and the game activity reads this exact key.
        assertEquals("touch_handedness", TouchPreferences.HANDEDNESS)
        assertEquals("launcher_preferences", TouchPreferences.FILE)
    }
}
