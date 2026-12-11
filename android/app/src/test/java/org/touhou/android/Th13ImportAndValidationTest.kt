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

class Th13ImportAndValidationTest {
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
    fun `folder planner requires th13 dat and collects optional bgm font and score`() {
        val empty = FolderImport.planForFolder("th13", emptyList())
        assertTrue(empty is FolderImport.Result.Rejection)

        val missingDat = FolderImport.planForFolder(
            "th13",
            listOf(FolderImport.Candidate("thbgm.dat", "."))
        )
        assertTrue(missingDat is FolderImport.Result.Rejection)
        assertTrue((missingDat as FolderImport.Result.Rejection).reason.contains("th13.dat"))

        val ready = FolderImport.planForFolder(
            "th13",
            listOf(
                FolderImport.Candidate("th13.dat", "."),
                FolderImport.Candidate("thbgm.dat", "BGM"),
                FolderImport.Candidate("msgothic.ttc", "."),
                FolderImport.Candidate("scoreth13.dat", ".")
            )
        )
        assertTrue(ready is FolderImport.Result.Ready)
        val plan = (ready as FolderImport.Result.Ready).plan
        assertEquals("th13.dat", plan[0].targetName)
        assertTrue(plan[0].required)
        assertTrue(plan.any { it.targetName == "thbgm.dat" && !it.required })
        assertTrue(plan.any { it.targetName == "msgothic.ttc" && !it.required })
        assertTrue(plan.any { it.targetName == "scoreth13.dat" && !it.required })
    }

    @Test
    fun `folder planner imports the ogg music build under its own name`() {
        // Issue: a TH13 install whose music is the Ogg Vorbis build ships
        // `thbgmogg.dat` and no `thbgm.dat` at all, so an import that only knew the
        // PCM name copied no music and then told the player none had been found --
        // while the file sat in the folder they had just picked.
        assertTrue(Th13ImportRules.isBgmName("thbgmogg.dat"))
        assertTrue(Th13ImportRules.isBgmName("THBGMOGG.DAT"))
        assertEquals("thbgmogg.dat", Th13ImportRules.bgmTargetName("THBGMOGG.DAT"))
        assertEquals("thbgm.dat", Th13ImportRules.bgmTargetName("thbgm.dat"))

        val ready = FolderImport.planForFolder(
            "th13",
            listOf(
                FolderImport.Candidate("th13.dat", "."),
                FolderImport.Candidate("thbgmogg.dat", ".")
            )
        )
        assertTrue(ready is FolderImport.Result.Ready)
        val plan = (ready as FolderImport.Result.Ready).plan
        val music = plan.single { it.role == Th13ImportRules.ROLE_MUSIC }
        assertEquals("thbgmogg.dat", music.sourceName)
        // Renamed to the lower-case name the engine opens, and kept as the ogg file:
        // storing it as thbgm.dat would hand the engine a container it cannot read.
        assertEquals("thbgmogg.dat", music.targetName)
        assertFalse(music.required)
    }

    @Test
    fun `folder planner maps alternate th13e dat onto canonical th13 dat`() {
        val ready = FolderImport.planForFolder(
            "th13",
            listOf(FolderImport.Candidate("th13e.dat", "."))
        )
        assertTrue(ready is FolderImport.Result.Ready)
        val plan = (ready as FolderImport.Result.Ready).plan
        assertEquals(listOf("th13.dat"), plan.map { it.targetName })
        assertEquals(listOf("th13e.dat"), plan.map { it.sourceName })
    }

    @Test
    fun `jvm validation accepts valid synthetic tha1 and zwav and rejects corrupt archives`() {
        val dir = temp.newFolder("th13_valid")
        writeSyntheticTha1(File(dir, "th13.dat"))
        val bgm = File(dir, "thbgm.dat")
        writeSyntheticZwav(bgm)

        assertTrue(Th13InstallValidation.isValidContentFile(File(dir, "th13.dat")))
        assertTrue(Th13InstallValidation.isValidBgmFile(bgm))
        assertTrue(Th13InstallValidation.inspect(dir) is Th13InstallValidation.Outcome.Ready)

        val badBgm = File(dir, "bad_bgm.dat")
        writeSyntheticZwav(badBgm, corruptMagic = true)
        assertFalse(Th13InstallValidation.isValidBgmFile(badBgm))

        val badDir = temp.newFolder("th13_corrupt")
        writeSyntheticTha1(File(badDir, "th13.dat"), corruptMagic = true)
        assertFalse(Th13InstallValidation.isValidContentFile(File(badDir, "th13.dat")))
        assertTrue(Th13InstallValidation.inspect(badDir) is Th13InstallValidation.Outcome.Rejected)
    }

    @Test
    fun `launch config error handoff and launch report game detection cover th13`() {
        val saveDir = temp.newFolder("th13_saves")
        assertNull(Th13LaunchConfig.consumeLastError(saveDir))
        File(saveDir, Th13LaunchConfig.LAST_ERROR_FILE).writeText("Missing th13.dat\nMore info")
        val text = Th13LaunchConfig.consumeLastError(saveDir)
        assertEquals("Missing th13.dat\nMore info", text)
        assertEquals("Missing th13.dat", Th13LaunchConfig.headline(text!!))
        assertNull(Th13LaunchConfig.consumeLastError(saveDir))

        assertEquals("th13", LaunchReport.gameOf("TH13 could not start\n===================="))
        assertTrue(TitleCatalog.isPlayable("th13"))
    }
}
