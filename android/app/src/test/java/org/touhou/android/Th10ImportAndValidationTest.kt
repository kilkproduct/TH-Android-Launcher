package org.touhou.android

import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class Th10ImportAndValidationTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    /** Encrypts a 16-byte THA1 header matching th10::transform_resource(..., true). */
    private fun encryptTha1Header(
        magic: Int = 0x31414854, // "THA1"
        capacity: Int = 256,
        packedLen: Int = 64,
        count: Int = 3,
    ): ByteArray {
        val raw = ByteBuffer.allocate(16).order(ByteOrder.LITTLE_ENDIAN)
            .putInt(magic)
            .putInt(capacity + 0x075BCD15)
            .putInt(packedLen + 0x3ADE68B1)
            .putInt(count - (-0x08180754))
            .array()
        val out = ByteArray(16)
        var key = 0x1B
        var d = 0
        for (lane in 0..1) {
            var s = 15 - lane
            repeat(8) {
                out[d] = (raw[s].toInt() xor key).toByte()
                key = (key + 0x37) and 0xFF
                s -= 2
                d += 1
            }
        }
        return out
    }

    private fun writeSyntheticTha1(file: File, packedLen: Int = 64) {
        val header = encryptTha1Header(packedLen = packedLen)
        val body = ByteArray(packedLen + 32)
        file.outputStream().use {
            it.write(header)
            it.write(body)
        }
    }

    @Test
    fun planFolderAcceptsFullTh10Folder() {
        val candidates = listOf(
            FolderImport.Candidate("th10.dat", "."),
            FolderImport.Candidate("thbgm.dat", "."),
            FolderImport.Candidate("msgothic.ttc", "."),
            FolderImport.Candidate("scoreth10.dat", "."),
            FolderImport.Candidate("th10.cfg", "."),
        )
        val result = FolderImport.planForFolder("th10", candidates)
        assertTrue(result is FolderImport.Result.Ready)
        val plan = (result as FolderImport.Result.Ready).plan
        assertEquals(
            listOf("th10.dat", "thbgm.dat", "msgothic.ttc", "scoreth10.dat", "th10.cfg"),
            plan.map { it.targetName }
        )
        assertTrue(plan.first { it.targetName == "th10.dat" }.required)
        assertFalse(plan.first { it.targetName == "thbgm.dat" }.required)
        assertFalse(plan.first { it.targetName == "msgothic.ttc" }.required)
    }

    @Test
    fun planFolderAcceptsMinimalTh10DatOnly() {
        val result = Th10ImportRules.planFolder(listOf(FolderImport.Candidate("TH10.DAT", ".")))
        assertTrue(result is FolderImport.Result.Ready)
        val plan = (result as FolderImport.Result.Ready).plan
        assertEquals(1, plan.size)
        assertEquals("th10.dat", plan[0].targetName)
        assertEquals("TH10.DAT", plan[0].sourceName)
    }

    @Test
    fun planFolderAcceptsMoriyaShrineThcrapStandaloneLayout() {
        val candidates = listOf(
            FolderImport.Candidate("th10.dat", "."),
            FolderImport.Candidate("thbgm.dat", "."),
            FolderImport.Candidate("th10.exe", "."),
            FolderImport.Candidate("th10 (thpatch-en).exe", "."),
            FolderImport.Candidate("custom.exe", "."),
            FolderImport.Candidate("scoreth10.dat", "."),
            FolderImport.Candidate("readme.txt", "."),
        )
        val result = FolderImport.planForFolder("th10", candidates)
        assertTrue(result is FolderImport.Result.Ready)
        val plan = (result as FolderImport.Result.Ready).plan
        assertEquals(listOf("th10.dat", "thbgm.dat", "scoreth10.dat"), plan.map { it.targetName })
    }

    @Test
    fun planFolderAcceptsStaticPatchedTh10eDatFallbackAndPrefersTh10Dat() {
        val fallbackOnly = Th10ImportRules.planFolder(
            listOf(
                FolderImport.Candidate("th10e.dat", "."),
                FolderImport.Candidate("thbgm.dat", "."),
            )
        )
        assertTrue(fallbackOnly is FolderImport.Result.Ready)
        val fallbackPlan = (fallbackOnly as FolderImport.Result.Ready).plan
        assertEquals("th10e.dat", fallbackPlan.first { it.targetName == "th10.dat" }.sourceName)

        val both = Th10ImportRules.planFolder(
            listOf(
                FolderImport.Candidate("th10e.dat", "."),
                FolderImport.Candidate("th10.dat", "."),
            )
        )
        assertTrue(both is FolderImport.Result.Ready)
        val bothPlan = (both as FolderImport.Result.Ready).plan
        assertEquals("th10.dat", bothPlan.first { it.targetName == "th10.dat" }.sourceName)
    }

    @Test
    fun planFolderFindsOptionalBgmInSubfolderAndPrefersRoot() {
        val subOnly = Th10ImportRules.planFolder(
            listOf(
                FolderImport.Candidate("th10.dat", "."),
                FolderImport.Candidate("thbgm.dat", "BGM"),
            )
        ) as FolderImport.Result.Ready
        assertEquals("BGM", subOnly.plan.first { it.targetName == "thbgm.dat" }.directory)

        val both = Th10ImportRules.planFolder(
            listOf(
                FolderImport.Candidate("th10.dat", "."),
                FolderImport.Candidate("thbgm.dat", "BGM"),
                FolderImport.Candidate("thbgm.dat", "."),
            )
        ) as FolderImport.Result.Ready
        assertEquals(".", both.plan.first { it.targetName == "thbgm.dat" }.directory)
    }

    @Test
    fun planFolderRejectsEmptyAndWrongGameFolders() {
        assertTrue(Th10ImportRules.planFolder(emptyList()) is FolderImport.Result.Rejection)
        val wrongGame = Th10ImportRules.planFolder(
            listOf(
                FolderImport.Candidate("th09.dat", "."),
                FolderImport.Candidate("thbgm.dat", "."),
            )
        )
        assertTrue(wrongGame is FolderImport.Result.Rejection)
        assertTrue((wrongGame as FolderImport.Result.Rejection).reason.contains("th10.dat"))
    }

    @Test
    fun validationAcceptsValidTha1AndRejectsCorruptOrWrongGame() {
        val dir = tempFolder.newFolder("th10_valid")
        val dat = File(dir, "th10.dat")
        writeSyntheticTha1(dat)
        assertTrue(Th10InstallValidation.hasValidTha1HeaderJvm(dat))
        assertEquals(Th10InstallValidation.Outcome.Ready, Th10InstallValidation.inspect(dir))

        // Corrupt font should be rejected, missing font is allowed.
        val badFont = File(dir, "msgothic.ttc").apply { writeText("not a font") }
        assertTrue(Th10InstallValidation.inspect(dir) is Th10InstallValidation.Outcome.Rejected)
        badFont.delete()

        // Valid TrueType font is accepted.
        File(dir, "msgothic.ttc").writeBytes(byteArrayOf('t'.code.toByte(), 't'.code.toByte(), 'c'.code.toByte(), 'f'.code.toByte(), 0, 1, 0, 0))
        assertEquals(Th10InstallValidation.Outcome.Ready, Th10InstallValidation.inspect(dir))

        // PBGZ (TH08/TH09) archive renamed to th10.dat must be rejected.
        dat.writeBytes(byteArrayOf('P'.code.toByte(), 'B'.code.toByte(), 'G'.code.toByte(), 'Z'.code.toByte()) + ByteArray(64))
        assertFalse(Th10InstallValidation.hasValidTha1HeaderJvm(dat))
        assertTrue(Th10InstallValidation.inspect(dir) is Th10InstallValidation.Outcome.Rejected)
    }

    @Test
    fun bgmValidationChecksZwavHeader() {
        val good = tempFolder.newFile("good_thbgm.dat")
        good.writeBytes(byteArrayOf('Z'.code.toByte(), 'W'.code.toByte(), 'A'.code.toByte(), 'V'.code.toByte()) + ByteArray(64))
        assertTrue(Th10InstallValidation.hasValidBgmHeaderJvm(good))

        val bad = tempFolder.newFile("bad_thbgm.dat")
        bad.writeBytes(byteArrayOf('R'.code.toByte(), 'I'.code.toByte(), 'F'.code.toByte(), 'F'.code.toByte()) + ByteArray(64))
        assertFalse(Th10InstallValidation.hasValidBgmHeaderJvm(bad))

        val tiny = tempFolder.newFile("tiny_thbgm.dat")
        tiny.writeBytes(byteArrayOf('Z'.code.toByte(), 'W'.code.toByte(), 'A'.code.toByte(), 'V'.code.toByte()))
        assertFalse(Th10InstallValidation.hasValidBgmHeaderJvm(tiny))
    }

    @Test
    fun launchConfigConsumesLastErrorAndExtractsHeadline() {
        val saveDir = tempFolder.newFolder("saves_th10")
        assertNull(Th10LaunchConfig.consumeLastError(saveDir))
        File(saveDir, Th10LaunchConfig.LAST_ERROR_FILE).writeText("\nFailed to open th10.dat\nsecond line\n")
        val text = Th10LaunchConfig.consumeLastError(saveDir)
        assertEquals("Failed to open th10.dat\nsecond line", text)
        assertNull(Th10LaunchConfig.consumeLastError(saveDir))
        assertEquals("Failed to open th10.dat", Th10LaunchConfig.headline(text!!))
    }

    @Test
    fun catalogLaunchReportAndFontRulesIncludeTh10WithoutRegressingTh06ToTh09() {
        assertTrue(TitleCatalog.all.map { it.id }.containsAll(listOf("th06", "th07", "th08", "th09", "th10", "th11", "th12", "th13", "th14", "th15", "th16", "th17", "th19", "th20")))
        val th10 = TitleCatalog.all.first { it.id == "th10" }
        assertEquals("TH10", th10.code)
        assertEquals("2007", th10.year)
        assertEquals("Mountain of Faith", th10.subtitle)
        assertEquals("th10", LaunchReport.gameOf("TH10 could not start\ndetails"))
        assertEquals(listOf("msgothic.ttc"), FontInstallRules.namesFor("th10"))
    }
}
