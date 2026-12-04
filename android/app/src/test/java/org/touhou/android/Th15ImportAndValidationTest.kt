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

class Th15ImportAndValidationTest {
    @Rule
    @JvmField
    val temp = TemporaryFolder()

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

    private fun writeSyntheticTha1(file: File, corruptMagic: Boolean = false) {
        val plain = ByteBuffer.allocate(16).order(ByteOrder.LITTLE_ENDIAN)
            .putInt(if (corruptMagic) 0xDEADBEEF.toInt() else 0x31414854) // "THA1"
            .putInt(256 + 123456789)
            .putInt(32 + 987654321)
            .putInt(4 + 135792468)
            .array()
        file.writeBytes(encryptTha1Header16(plain) + ByteArray(48) { 0x5A })
    }

    private fun writeSyntheticZwav(file: File, corruptMagic: Boolean = false) {
        val header = ByteBuffer.allocate(16).order(ByteOrder.LITTLE_ENDIAN)
            .putInt(if (corruptMagic) 0x12345678 else 0x5641575A) // "ZWAV"
            .putInt(1)
            .putInt(16)
            .putInt(44100)
            .array()
        file.writeBytes(header + ByteArray(64))
    }

    @Test
    fun `folder planner requires th15 dat and collects optional bgm font and score`() {
        val empty = FolderImport.planForFolder("th15", emptyList())
        assertTrue(empty is FolderImport.Result.Rejection)

        val missingDat = FolderImport.planForFolder(
            "th15",
            listOf(FolderImport.Candidate("thbgm.dat", "."))
        )
        assertTrue(missingDat is FolderImport.Result.Rejection)
        assertTrue((missingDat as FolderImport.Result.Rejection).reason.contains("th15.dat"))

        val ready = FolderImport.planForFolder(
            "th15",
            listOf(
                FolderImport.Candidate("th15.dat", "."),
                FolderImport.Candidate("thbgm.dat", "BGM"),
                FolderImport.Candidate("msgothic.ttc", "."),
                FolderImport.Candidate("scoreth15.dat", ".")
            )
        )
        assertTrue(ready is FolderImport.Result.Ready)
        val plan = (ready as FolderImport.Result.Ready).plan
        assertEquals("th15.dat", plan[0].targetName)
        assertTrue(plan[0].required)
        assertTrue(plan.any { it.targetName == "thbgm.dat" && !it.required })
        assertTrue(plan.any { it.targetName == "msgothic.ttc" && !it.required })
        assertTrue(plan.any { it.targetName == "scoreth15.dat" && !it.required })
    }

    @Test
    fun `folder planner maps alternate th15e dat onto canonical th15 dat`() {
        val ready = FolderImport.planForFolder(
            "th15",
            listOf(FolderImport.Candidate("th15e.dat", "."))
        )
        assertTrue(ready is FolderImport.Result.Ready)
        val plan = (ready as FolderImport.Result.Ready).plan
        assertEquals(listOf("th15.dat"), plan.map { it.targetName })
        assertEquals(listOf("th15e.dat"), plan.map { it.sourceName })
    }

    @Test
    fun `validation accepts valid THA1 archive and rejects corrupt archive or font`() {
        val dir = temp.newFolder("th15")
        val dat = File(dir, "th15.dat")
        writeSyntheticTha1(dat)
        assertEquals(Th15InstallValidation.Outcome.Ready, Th15InstallValidation.inspect(dir))

        val bgm = File(dir, "thbgm.dat")
        writeSyntheticZwav(bgm)
        assertTrue(Th15InstallValidation.isValidBgmFile(bgm))
        writeSyntheticZwav(bgm, corruptMagic = true)
        assertFalse(Th15InstallValidation.isValidBgmFile(bgm))

        val font = File(dir, "msgothic.ttc")
        font.writeBytes(byteArrayOf('t'.code.toByte(), 't'.code.toByte(), 'c'.code.toByte(), 'f'.code.toByte(), 0, 1))
        assertEquals(Th15InstallValidation.Outcome.Ready, Th15InstallValidation.inspect(dir))

        font.writeText("not a font")
        assertTrue(Th15InstallValidation.inspect(dir) is Th15InstallValidation.Outcome.Rejected)
        font.delete()

        writeSyntheticTha1(dat, corruptMagic = true)
        assertTrue(Th15InstallValidation.inspect(dir) is Th15InstallValidation.Outcome.Rejected)
    }

    @Test
    fun `launch config consumes and deletes last_error txt and catalog includes th15`() {
        val saveDir = temp.newFolder("saves_th15")
        assertNull(Th15LaunchConfig.consumeLastError(saveDir))
        File(saveDir, Th15LaunchConfig.LAST_ERROR_FILE).writeText("TH15 could not start\n\nMissing th15.dat")
        val consumed = Th15LaunchConfig.consumeLastError(saveDir)
        assertEquals("TH15 could not start", Th15LaunchConfig.headline(consumed!!))
        assertNull(Th15LaunchConfig.consumeLastError(saveDir))

        val meta = TitleCatalog.all.first { it.id == "th15" }
        assertEquals("TH15", meta.code)
        assertEquals("2015", meta.year)
    }
}
