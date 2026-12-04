package org.touhou.android

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LauncherUiLogicTest {
    @Test
    fun pickFeaturedTitlePrefersFirstInstalledTitleAndFallsBackToFirstInCatalog() {
        val noneInstalled = mapOf(
            "th06" to false,
            "th07" to false,
            "th08" to false,
            "th09" to false,
            "th10" to false,
        )
        assertEquals("th06", LauncherUiLogic.pickFeaturedTitle(TitleCatalog.all, noneInstalled).id)

        val th10Installed = noneInstalled + ("th10" to true)
        assertEquals("th10", LauncherUiLogic.pickFeaturedTitle(TitleCatalog.all, th10Installed).id)

        val th08AndTh10 = th10Installed + ("th08" to true)
        assertEquals("th08", LauncherUiLogic.pickFeaturedTitle(TitleCatalog.all, th08AndTh10).id)
    }

    @Test
    fun titleStatusLineReportsTruthfulPerTitleState() {
        assertEquals(
            "Working...",
            LauncherUiLogic.titleStatusLine(installed = true, fontInstalled = true, patched = true, busy = true)
        )
        assertEquals(
            "Import PC folder",
            LauncherUiLogic.titleStatusLine(installed = false, fontInstalled = false, patched = false, busy = false)
        )
        assertEquals(
            "M+ 1p font",
            LauncherUiLogic.titleStatusLine(installed = true, fontInstalled = false, patched = false, busy = false)
        )
        assertEquals(
            "MS Gothic",
            LauncherUiLogic.titleStatusLine(installed = true, fontInstalled = true, patched = false, busy = false)
        )
        assertEquals(
            "English patch · M+ 1p font",
            LauncherUiLogic.titleStatusLine(installed = true, fontInstalled = false, patched = true, busy = false)
        )
        assertEquals(
            "English patch · MS Gothic",
            LauncherUiLogic.titleStatusLine(installed = true, fontInstalled = true, patched = true, busy = false)
        )
    }

    @Test
    fun looksLikeErrorNoticeDistinguishesErrorsFromSuccessMessages() {
        assertTrue(LauncherUiLogic.looksLikeErrorNotice("th10.dat is not a valid Touhou 10 archive."))
        assertTrue(LauncherUiLogic.looksLikeErrorNotice("Import failed: folder is missing th08.dat."))
        assertTrue(LauncherUiLogic.looksLikeErrorNotice("Could not open selected folder."))
        assertFalse(LauncherUiLogic.looksLikeErrorNotice("TH10 imported and ready to play."))
        assertFalse(LauncherUiLogic.looksLikeErrorNotice("English patch installed."))
    }
}
