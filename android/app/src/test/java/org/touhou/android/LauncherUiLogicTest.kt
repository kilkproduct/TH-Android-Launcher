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
            "th075" to false,
            "th08" to false,
            "th09" to false,
            "th095" to false,
            "th10" to false,
            "th11" to false,
            "th12" to false,
            "th13" to false,
            "th14" to false,
            "th15" to false,
            "th16" to false,
            "th17" to false,
            "th18" to false,
            "th19" to false,
            "th20" to false,
        )
        assertEquals(17, TitleCatalog.all.size)
        assertEquals("th06", LauncherUiLogic.pickFeaturedTitle(TitleCatalog.all, noneInstalled).id)
        assertEquals(0, LauncherUiLogic.pickInitialPageIndex(TitleCatalog.all, noneInstalled))
        assertEquals(0, LauncherUiLogic.installedCount(TitleCatalog.all, noneInstalled))

        val th12Installed = noneInstalled + ("th12" to true)
        assertEquals("th12", LauncherUiLogic.pickFeaturedTitle(TitleCatalog.all, th12Installed).id)
        // TH07.5 sits between TH07 and TH08, and TH09.5 between TH09 and TH10,
        // so both shift every index after them: TH12 is the ninth title and
        // TH08 the fourth (TH09.5 comes after it).
        assertEquals(8, LauncherUiLogic.pickInitialPageIndex(TitleCatalog.all, th12Installed))
        assertEquals(1, LauncherUiLogic.installedCount(TitleCatalog.all, th12Installed))

        val th08AndTh12 = th12Installed + ("th08" to true)
        assertEquals("th08", LauncherUiLogic.pickFeaturedTitle(TitleCatalog.all, th08AndTh12).id)
        assertEquals(3, LauncherUiLogic.pickInitialPageIndex(TitleCatalog.all, th08AndTh12))
        assertEquals(2, LauncherUiLogic.installedCount(TitleCatalog.all, th08AndTh12))
    }

    @Test
    fun `stage summary uses consistent import game files copy across all titles`() {
        for (title in TitleCatalog.all) {
            assertEquals(
                "Import game files to play",
                LauncherUiLogic.stageSummary(title, installed = false, fontInstalled = false, patched = false)
            )
            assertFalse(
                LauncherUiLogic.requiredArchiveSummary(title.id).contains("PC", ignoreCase = true)
            )
            assertFalse(
                LauncherUiLogic.requiredArchiveSummary(title.id).contains(".dat", ignoreCase = true)
            )
        }
        val th12 = TitleCatalog.of("th12")
        assertEquals(
            "Bundled M+ 1p font · Touch & gamepad",
            LauncherUiLogic.stageSummary(th12, installed = true, fontInstalled = false, patched = false)
        )
        assertEquals(
            "Japanese font ready · Touch & gamepad",
            LauncherUiLogic.stageSummary(th12, installed = true, fontInstalled = true, patched = false)
        )
        // "Translation", not "English": the launcher installs whichever language
        // is chosen, so a fixed English label would be wrong for the rest.
        assertEquals(
            "Translation patch · Japanese font ready · Touch & gamepad",
            LauncherUiLogic.stageSummary(th12, installed = true, fontInstalled = true, patched = true)
        )
    }

    @Test
    fun `error notice classifier separates failures from success confirmations`() {
        assertTrue(LauncherUiLogic.looksLikeErrorNotice("th12.exe is not a valid Touhou 12 v1.00b executable."))
        assertTrue(LauncherUiLogic.looksLikeErrorNotice("Import failed: folder is missing th12.dat."))
        assertTrue(LauncherUiLogic.looksLikeErrorNotice("Could not open selected folder."))
        assertFalse(LauncherUiLogic.looksLikeErrorNotice("TH12 game files imported and ready to play."))
        assertFalse(LauncherUiLogic.looksLikeErrorNotice("English patch installed."))
    }

    @Test
    fun `poster sample size selects largest power of two covering requested bounds`() {
        assertEquals(1, PosterDecodeMath.computeSampleSize(0, 0, 128, 128))
        assertEquals(1, PosterDecodeMath.computeSampleSize(200, 197, 128, 128))
        assertEquals(2, PosterDecodeMath.computeSampleSize(286, 281, 128, 128))
        assertEquals(2, PosterDecodeMath.computeSampleSize(500, 494, 128, 128))
        assertEquals(4, PosterDecodeMath.computeSampleSize(640, 637, 128, 128))
        assertEquals(1, PosterDecodeMath.computeSampleSize(640, 637, 640, 640))
    }

    @Test
    fun `credits catalog covers app repo, TH06 through TH20, and valid https links`() {
        assertEquals("https://github.com/kilkproduct/TH-Android-Launcher", CreditsCatalog.PROJECT_REPO_URL)
        assertTrue(
            "App credit entry must include TH Android Launcher repo link",
            CreditsCatalog.appCredits.any {
                it.title == CreditsCatalog.PROJECT_NAME && it.url == CreditsCatalog.PROJECT_REPO_URL
            },
        )
        val engineText = CreditsCatalog.engineCredits.joinToString("\n") { "${it.title} ${it.detail}" }
        for (num in 6..20) {
            val code = "TH%02d".format(num)
            assertTrue("Missing credit entry for $code", engineText.contains(code))
        }
        for (entry in CreditsCatalog.all) {
            assertTrue(entry.title.isNotBlank())
            assertTrue(entry.license.isNotBlank())
            entry.url?.let { url ->
                assertTrue("Credit link must use HTTPS: $url", url.startsWith("https://"))
            }
        }
    }
}
