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

class Th19ImportAndValidationTest {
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
    fun `folder planner requires th19 dat and collects optional bgm font and score`() {
        val empty = FolderImport.planForFolder("th19", emptyList())
        assertTrue(empty is FolderImport.Result.Rejection)

        val missingDat = FolderImport.planForFolder(
            "th19",
            listOf(FolderImport.Candidate("thbgm.dat", "."))
        )
        assertTrue(missingDat is FolderImport.Result.Rejection)
        assertTrue((missingDat as FolderImport.Result.Rejection).reason.contains("th19.dat"))

        val ready = FolderImport.planForFolder(
            "th19",
            listOf(
                FolderImport.Candidate("th19.dat", "."),
                FolderImport.Candidate("thbgm.dat", "BGM"),
                FolderImport.Candidate("msgothic.ttc", "."),
                FolderImport.Candidate("scoreth19.dat", ".")
            )
        )
        assertTrue(ready is FolderImport.Result.Ready)
        val plan = (ready as FolderImport.Result.Ready).plan
        assertEquals("th19.dat", plan[0].targetName)
        assertTrue(plan[0].required)
        assertTrue(plan.any { it.targetName == "thbgm.dat" && !it.required })
        assertTrue(plan.any { it.targetName == "msgothic.ttc" && !it.required })
        assertTrue(plan.any { it.targetName == "scoreth19.dat" && !it.required })
    }

    @Test
    fun `folder planner maps alternate th19e dat onto canonical th19 dat`() {
        val ready = FolderImport.planForFolder(
            "th19",
            listOf(FolderImport.Candidate("th19e.dat", "."))
        )
        assertTrue(ready is FolderImport.Result.Ready)
        val plan = (ready as FolderImport.Result.Ready).plan
        assertEquals(listOf("th19.dat"), plan.map { it.targetName })
        assertEquals(listOf("th19e.dat"), plan.map { it.sourceName })
    }

    @Test
    fun `jvm validation accepts valid synthetic tha1 and zwav and rejects corrupt archives`() {
        val dir = temp.newFolder("th19_valid")
        writeSyntheticTha1(File(dir, "th19.dat"))
        val bgm = File(dir, "thbgm.dat")
        writeSyntheticZwav(bgm)

        assertTrue(Th19InstallValidation.isValidContentFile(File(dir, "th19.dat")))
        assertTrue(Th19InstallValidation.isValidBgmFile(bgm))
        assertTrue(Th19InstallValidation.inspect(dir) is Th19InstallValidation.Outcome.Ready)

        val badBgm = File(dir, "bad_bgm.dat")
        writeSyntheticZwav(badBgm, corruptMagic = true)
        assertFalse(Th19InstallValidation.isValidBgmFile(badBgm))

        val badDir = temp.newFolder("th19_corrupt")
        writeSyntheticTha1(File(badDir, "th19.dat"), corruptMagic = true)
        assertFalse(Th19InstallValidation.isValidContentFile(File(badDir, "th19.dat")))
        assertTrue(Th19InstallValidation.inspect(badDir) is Th19InstallValidation.Outcome.Rejected)
    }

    @Test
    fun `launch config error handoff and launch report game detection cover th19`() {
        val saveDir = temp.newFolder("th19_saves")
        assertNull(Th19LaunchConfig.consumeLastError(saveDir))
        File(saveDir, Th19LaunchConfig.LAST_ERROR_FILE).writeText("Missing th19.dat\nMore info")
        val text = Th19LaunchConfig.consumeLastError(saveDir)
        assertEquals("Missing th19.dat\nMore info", text)
        assertEquals("Missing th19.dat", Th19LaunchConfig.headline(text!!))
        assertNull(Th19LaunchConfig.consumeLastError(saveDir))

        assertEquals("th19", LaunchReport.gameOf("TH19 could not start\n===================="))
        assertTrue(TitleCatalog.isPlayable("th19"))
    }
}
