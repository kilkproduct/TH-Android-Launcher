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

    private fun notFound(searched: Boolean) =
        DeviceFontScan.Result.NotFound(searchedSharedStorage = searched)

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
        assertEquals(FontSetupState.ScanMessage.NOT_LOOKED, FontSetupState.message(null))
    }

    @Test
    fun `a copy on the device is reported as found`() {
        val found = DeviceFontScan.Result.Found(
            uri = android.net.Uri.EMPTY,
            displayPath = "Download/msgothic.ttc"
        )
        assertEquals(FontSetupState.ScanMessage.FOUND_ON_DEVICE, FontSetupState.message(found))
    }

    @Test
    fun `an incomplete search is not reported as not found`() {
        // The app cannot see most of shared storage on Android 13 and later, so
        // "not found" there would be a claim it cannot support.
        assertEquals(
            FontSetupState.ScanMessage.NOT_FOUND_LOOKED_PARTIALLY,
            FontSetupState.message(notFound(searchedSharedStorage = false))
        )
        assertEquals(
            FontSetupState.ScanMessage.NOT_FOUND,
            FontSetupState.message(notFound(searchedSharedStorage = true))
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
