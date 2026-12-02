package org.touhou.android

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The first-launch screen is the first thing a player sees, so both ways it can
 * be wrong matter: nagging someone who already has the font, and hiding the one
 * step that makes Play work are equally bad.
 */
class FontSetupStateTest {

    @Test
    fun `the screen is shown only when the font is missing`() {
        assertEquals(
            FontSetupState.Screen.ASK,
            FontSetupState.screen(fontInstalled = false, permanentlyDismissed = false)
        )
        assertEquals(
            FontSetupState.Screen.NOT_NEEDED,
            FontSetupState.screen(fontInstalled = true, permanentlyDismissed = false)
        )
    }

    @Test
    fun `a dismissed screen stays dismissed even without a font`() {
        // The player can still install from a title page; showing the screen again
        // on every launch would ignore a decision they already made.
        assertEquals(
            FontSetupState.Screen.NOT_NEEDED,
            FontSetupState.screen(fontInstalled = false, permanentlyDismissed = true)
        )
    }

    @Test
    fun `no search yet is not reported as not found`() {
        assertEquals(
            FontSetupState.ScanMessage.NOT_LOOKED,
            FontSetupState.message(searchFinished = false, found = false, searchedSharedStorage = false)
        )
    }

    @Test
    fun `a copy on the device is reported as found`() {
        assertEquals(
            FontSetupState.ScanMessage.FOUND_ON_DEVICE,
            FontSetupState.message(searchFinished = true, found = true, searchedSharedStorage = false)
        )
    }

    @Test
    fun `an incomplete search is not reported as not found`() {
        // The app cannot see most of shared storage on Android 13 and later, so
        // "not found" there would be a claim it cannot support.
        assertEquals(
            FontSetupState.ScanMessage.NOT_FOUND_LOOKED_PARTIALLY,
            FontSetupState.message(searchFinished = true, found = false, searchedSharedStorage = false)
        )
        assertEquals(
            FontSetupState.ScanMessage.NOT_FOUND,
            FontSetupState.message(searchFinished = true, found = false, searchedSharedStorage = true)
        )
    }

    @Test
    fun `the permission is offered only when it exists and is not granted`() {
        assertTrue(FontSetupState.shouldRequestPermission("android.permission.READ_EXTERNAL_STORAGE", granted = false))
        assertFalse(FontSetupState.shouldRequestPermission("android.permission.READ_EXTERNAL_STORAGE", granted = true))
        // No permission widens the search on Android 13 and later: offering one
        // would ask for something that changes nothing.
        assertFalse(FontSetupState.shouldRequestPermission(null, granted = false))
    }

    @Test
    fun `a shipped font removes the requirement`() {
        // The app cannot redistribute MS Gothic, and a font that works is all a
        // game needs; MS Gothic is then a preference, not a step.
        assertEquals(FontSetupState.Offer.OPTIONAL, FontSetupState.offer(fontWorks = true, bundledAvailable = true))
        assertEquals(FontSetupState.Offer.OPTIONAL, FontSetupState.offer(fontWorks = true, bundledAvailable = false))
    }

    @Test
    fun `a shipped font is never announced as missing`() {
        // The bug this replaces: a first screen that demanded a font the APK
        // already contains.
        assertEquals(FontSetupState.Offer.NONE, FontSetupState.offer(fontWorks = false, bundledAvailable = true))
    }

    @Test
    fun `without any font at all the step is required`() {
        assertEquals(FontSetupState.Offer.REQUIRED, FontSetupState.offer(fontWorks = false, bundledAvailable = false))
    }

    @Test
    fun `the install button says what it will do`() {
        assertEquals(
            "Install the copy found on this device",
            FontSetupState.installLabel(FontSetupState.ScanMessage.FOUND_ON_DEVICE)
        )
        assertEquals(
            "Choose msgothic.ttc",
            FontSetupState.installLabel(FontSetupState.ScanMessage.NOT_FOUND)
        )
    }
}
