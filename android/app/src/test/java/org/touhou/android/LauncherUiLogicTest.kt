package org.touhou.android

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LauncherUiLogicTest {

    @Test
    fun `featured title and initial stage page pick first installed title or first catalog title`() {
        val noneInstalled = mapOf(
            "th06" to false,
            "th07" to false,
            "th08" to false,
            "th09" to false,
            "th10" to false,
            "th11" to false,
        )
        assertEquals("th06", LauncherUiLogic.pickFeaturedTitle(TitleCatalog.all, noneInstalled).id)
        assertEquals(0, LauncherUiLogic.pickInitialPageIndex(TitleCatalog.all, noneInstalled))
        assertEquals(0, LauncherUiLogic.installedCount(TitleCatalog.all, noneInstalled))

        val th11Installed = noneInstalled + ("th11" to true)
        assertEquals("th11", LauncherUiLogic.pickFeaturedTitle(TitleCatalog.all, th11Installed).id)
        assertEquals(5, LauncherUiLogic.pickInitialPageIndex(TitleCatalog.all, th11Installed))
        assertEquals(1, LauncherUiLogic.installedCount(TitleCatalog.all, th11Installed))

        val th08AndTh11 = th11Installed + ("th08" to true)
        assertEquals("th08", LauncherUiLogic.pickFeaturedTitle(TitleCatalog.all, th08AndTh11).id)
        assertEquals(2, LauncherUiLogic.pickInitialPageIndex(TitleCatalog.all, th08AndTh11))
        assertEquals(2, LauncherUiLogic.installedCount(TitleCatalog.all, th08AndTh11))
    }

    @Test
    fun `stage summary reflects import, font, and English patch state cleanly`() {
        val th11 = TitleCatalog.of("th11")
        assertTrue(
            LauncherUiLogic.stageSummary(th11, installed = false, fontInstalled = false, patched = false)
                .contains("th11.dat")
        )
        assertEquals(
            "Bundled M+ 1p font · Touch & gamepad",
            LauncherUiLogic.stageSummary(th11, installed = true, fontInstalled = false, patched = false)
        )
        assertEquals(
            "Japanese font ready · Touch & gamepad",
            LauncherUiLogic.stageSummary(th11, installed = true, fontInstalled = true, patched = false)
        )
        assertEquals(
            "English patch · Japanese font ready · Touch & gamepad",
            LauncherUiLogic.stageSummary(TitleCatalog.of("th08"), installed = true, fontInstalled = true, patched = true)
        )
    }

    @Test
    fun `error notice classifier separates failures from success confirmations`() {
        assertTrue(LauncherUiLogic.looksLikeErrorNotice("th11.dat is not a valid Touhou 11 archive."))
        assertTrue(LauncherUiLogic.looksLikeErrorNotice("Import failed: folder is missing th08.dat."))
        assertTrue(LauncherUiLogic.looksLikeErrorNotice("Could not open selected folder."))
        assertFalse(LauncherUiLogic.looksLikeErrorNotice("TH11 imported and ready to play."))
        assertFalse(LauncherUiLogic.looksLikeErrorNotice("English patch installed."))
    }
}
