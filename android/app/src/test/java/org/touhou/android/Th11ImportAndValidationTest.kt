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

class Th11ImportAndValidationTest {
    @Rule
    @JvmField
    val tempFolder = TemporaryFolder()

    /** Encrypts a 16-byte THA1 header matching th11::resource_crypt(..., true). */
    private fun encryptTha1Header16(plain: ByteArray): ByteArray {
        val out = ByteArray(16)
        var key = 0x1B
        var s = 0
        for (lane in 0..1) {
            var d = 15 - lane
            repeat(8) {
                out[s] = (plain[d].toInt() xor key).toByte()
                key = (key + 0x37) and 0xFF
                s += 1
                d -= 2
            }
        }
        return out
    }

    private fun buildSyntheticTha1HeaderFile(
        file: File,
        capacity: Int = 256,
        packedLen: Int = 32,
        count: Int = 4,
    ) {
        val plain = ByteBuffer.allocate(16).order(ByteOrder.LITTLE_ENDIAN)
            .putInt(0x31414854) // "THA1"
            .putInt(capacity + 123456789)
            .putInt(packedLen + 987654321)
            .putInt(count + 135792468)
            .array()
        val encrypted = encryptTha1Header16(plain)
        file.writeBytes(encrypted + ByteArray(packedLen + 16) { 0x5A })
    }

    @Test
    fun `folder import plans th11 dat with optional bgm gothic mincho and saves`() {
        val candidates = listOf(
            FolderImport.Candidate("th11.dat", "."),
            FolderImport.Candidate("thbgm.dat", "BGM"),
            FolderImport.Candidate("msgothic.ttc", "."),
            FolderImport.Candidate("msmincho.ttc", "."),
            FolderImport.Candidate("scoreth11.dat", "."),
            FolderImport.Candidate("th11.cfg", "."),
        )
        val result = FolderImport.planForFolder("th11", candidates)
        assertTrue(result is FolderImport.Result.Ready)
        val plan = (result as FolderImport.Result.Ready).plan
        assertEquals(
            listOf("th11.dat", "thbgm.dat", "msgothic.ttc", "msmincho.ttc", "scoreth11.dat", "th11.cfg"),
            plan.map { it.targetName }
        )
        assertTrue(plan.first { it.targetName == "th11.dat" }.required)
        assertFalse(plan.first { it.targetName == "thbgm.dat" }.required)
        assertFalse(plan.first { it.targetName == "msmincho.ttc" }.required)
    }

    @Test
    fun `folder import supports static patched th11e dat and prefers canonical th11 dat`() {
        val fallback = FolderImport.planForFolder(
            "th11",
            listOf(FolderImport.Candidate("th11e.dat", "."), FolderImport.Candidate("thbgm.dat", "."))
        )
        assertTrue(fallback is FolderImport.Result.Ready)
        val fallbackPlan = (fallback as FolderImport.Result.Ready).plan
        assertEquals("th11e.dat", fallbackPlan.first { it.targetName == "th11.dat" }.sourceName)

        val both = FolderImport.planForFolder(
            "th11",
            listOf(FolderImport.Candidate("th11e.dat", "."), FolderImport.Candidate("th11.dat", "."))
        )
        val bothPlan = (both as FolderImport.Result.Ready).plan
        assertEquals("th11.dat", bothPlan.first { it.targetName == "th11.dat" }.sourceName)
    }

    @Test
    fun `folder import rejects missing th11 dat cleanly`() {
        val wrongGame = FolderImport.planForFolder("th11", listOf(FolderImport.Candidate("th10.dat", ".")))
        assertTrue(wrongGame is FolderImport.Result.Rejection)
        assertTrue((wrongGame as FolderImport.Result.Rejection).reason.contains("th11.dat"))
    }

    @Test
    fun `install validation accepts valid tha1 header and rejects corrupt fonts or pbgz`() {
        val dir = tempFolder.newFolder("th11_valid")
        val dat = File(dir, "th11.dat")
        buildSyntheticTha1HeaderFile(dat)
        assertTrue(Th11InstallValidation.hasValidTha1HeaderJvm(dat))
        assertEquals(Th11InstallValidation.Outcome.Ready, Th11InstallValidation.inspect(dir))

        // Corrupt msmincho.ttc is rejected; valid ttcf font is accepted.
        val mincho = File(dir, "msmincho.ttc")
        mincho.writeText("not a font")
        assertTrue(Th11InstallValidation.inspect(dir) is Th11InstallValidation.Outcome.Rejected)
        mincho.writeBytes(byteArrayOf('t'.code.toByte(), 't'.code.toByte(), 'c'.code.toByte(), 'f'.code.toByte(), 0, 1))
        assertEquals(Th11InstallValidation.Outcome.Ready, Th11InstallValidation.inspect(dir))

        // PBGZ renamed to th11.dat must be rejected.
        dat.writeBytes("PBGZ".toByteArray() + ByteArray(64))
        assertFalse(Th11InstallValidation.hasValidTha1HeaderJvm(dat))
        assertTrue(Th11InstallValidation.inspect(dir) is Th11InstallValidation.Outcome.Rejected)
    }

    @Test
    fun `bgm header validator accepts zwav and rejects invalid files`() {
        val good = tempFolder.newFile("thbgm_ok.dat")
        good.writeBytes("ZWAV".toByteArray() + ByteArray(64))
        assertTrue(Th11InstallValidation.hasValidBgmHeaderJvm(good))

        val bad = tempFolder.newFile("thbgm_bad.dat")
        bad.writeBytes("RIFF".toByteArray() + ByteArray(64))
        assertFalse(Th11InstallValidation.hasValidBgmHeaderJvm(bad))

        val tiny = tempFolder.newFile("thbgm_tiny.dat")
        tiny.writeBytes("ZWAV".toByteArray() + ByteArray(12))
        assertFalse(Th11InstallValidation.hasValidBgmHeaderJvm(tiny))
    }

    @Test
    fun `launch config error handoff consumes file and extracts headline`() {
        val saveDir = tempFolder.newFolder("saves_th11")
        assertNull(Th11LaunchConfig.consumeLastError(saveDir))
        File(saveDir, Th11LaunchConfig.LAST_ERROR_FILE).writeText("\nFailed to open th11.dat\nsecond line\n")
        val text = Th11LaunchConfig.consumeLastError(saveDir)
        assertEquals("Failed to open th11.dat\nsecond line", text)
        assertNull(Th11LaunchConfig.consumeLastError(saveDir))
        assertEquals("Failed to open th11.dat", Th11LaunchConfig.headline(text!!))
    }

    @Test
    fun `catalog launch report and font rules include th11 without regressing th06 to th10`() {
        assertTrue(TitleCatalog.all.map { it.id }.containsAll(listOf("th06", "th07", "th08", "th09", "th10", "th11", "th12", "th13", "th14", "th15", "th16", "th17", "th19", "th20")))
        val th11 = TitleCatalog.all.first { it.id == "th11" }
        assertEquals("TH11", th11.code)
        assertEquals("2008", th11.year)
        assertEquals("Subterranean Animism", th11.subtitle)
        assertEquals("th11", LaunchReport.gameOf("TH11 could not start\ndetails"))
        assertEquals(listOf("msgothic.ttc"), FontInstallRules.namesFor("th11"))
    }
}
