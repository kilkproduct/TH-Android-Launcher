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
    @get:Rule
    val temp = TemporaryFolder()

    private fun encryptHeaderBlock(plain: ByteArray): ByteArray {
        val out = ByteArray(plain.size)
        var k = 0x1B
        for (i in plain.indices) {
            out[i] = ((plain[i].toInt() and 0xFF) xor k).toByte()
            k = (k + 0x37) and 0xFF
        }
        return out
    }

    private fun writeSyntheticTha1(file: File, corruptMagic: Boolean = false) {
        val plain = ByteBuffer.allocate(16).order(ByteOrder.LITTLE_ENDIAN)
        plain.putInt(if (corruptMagic) 0xDEADBEEF.toInt() else 0x31414854) // "THA1"
        plain.putInt(64 + 123456)
        plain.putInt(32 + 345678)
        plain.putInt(4 + 567891)
        val header = encryptHeaderBlock(plain.array())
        val body = ByteArray(32) { 0x5A }
        file.writeBytes(header + body)
    }

    private fun writeSyntheticZwav(file: File, corrupt: Boolean = false) {
        val buf = ByteBuffer.allocate(32).order(ByteOrder.LITTLE_ENDIAN)
        buf.putInt(if (corrupt) 0x11223344 else 0x5641575A) // "ZWAV"
        buf.putInt(1)
        buf.putInt(16)
        buf.putInt(0)
        file.writeBytes(buf.array())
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
        assertTrue(plan.any { it.targetName == "thbgm.dat" && !it.required && it.directory == "BGM" })
        assertTrue(plan.any { it.targetName == "msgothic.ttc" && !it.required })
        assertTrue(plan.any { it.targetName == "scoreth13.dat" && !it.required })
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
    fun `install validation validates tha1 content archive zwav bgm and optional font`() {
        val dir = temp.newFolder("th13_valid")
        writeSyntheticTha1(File(dir, "th13.dat"))
        assertTrue(Th13InstallValidation.inspect(dir) is Th13InstallValidation.Outcome.Ready)
        assertTrue(Th13ImportRules.hasContent(dir))
        assertFalse(Th13ImportRules.hasMusic(dir))

        val bgm = File(dir, "thbgm.dat")
        writeSyntheticZwav(bgm)
        assertTrue(Th13InstallValidation.isValidBgmFile(bgm))
        assertTrue(Th13ImportRules.hasMusic(dir))

        val badBgm = File(temp.root, "bad_thbgm.dat")
        writeSyntheticZwav(badBgm, corrupt = true)
        assertFalse(Th13InstallValidation.isValidBgmFile(badBgm))

        val badDir = temp.newFolder("th13_corrupt")
        writeSyntheticTha1(File(badDir, "th13.dat"), corruptMagic = true)
        assertTrue(Th13InstallValidation.inspect(badDir) is Th13InstallValidation.Outcome.Rejected)

        File(dir, "msgothic.ttc").writeText("not-a-font")
        assertTrue(Th13InstallValidation.inspect(dir) is Th13InstallValidation.Outcome.Rejected)
    }

    @Test
    fun `launch config error handoff and launch report game detection cover th13`() {
        val saveDir = temp.newFolder("th13_saves")
        assertNull(Th13LaunchConfig.consumeLastError(saveDir))
        File(saveDir, Th13LaunchConfig.LAST_ERROR_FILE).writeText("TH13 initialize failed\ndetails")
        val error = Th13LaunchConfig.consumeLastError(saveDir)
        assertEquals("TH13 initialize failed\ndetails", error)
        assertEquals("TH13 initialize failed", Th13LaunchConfig.headline(error!!))
        assertNull(Th13LaunchConfig.consumeLastError(saveDir))

        assertEquals("th13", LaunchReport.gameOf("TH13 could not start\n===================="))
        assertTrue(TitleCatalog.isPlayable("th13"))
        assertEquals(31, SdlKey.KEYCODE_C.androidKeyCode)
    }
}
