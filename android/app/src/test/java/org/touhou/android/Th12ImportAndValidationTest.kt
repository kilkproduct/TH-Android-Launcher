package org.touhou.android

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

class Th12ImportAndValidationTest {

    @get:Rule
    val temp = TemporaryFolder()

    /** Builds a synthetic valid THA1 header + payload satisfying JVM validation. */
    private fun writeSyntheticTha1(file: File) {
        val rawHeader = ByteBuffer.allocate(16).order(ByteOrder.LITTLE_ENDIAN).apply {
            putInt(0x31414854) // "THA1"
            putInt(64 + 123456789)
            putInt(16 + 987654321)
            putInt(2 + 135792468)
        }.array()
        // Inverse of decryptTha1Header16: resource_crypt(raw, 16, {0x1b, 0x37, 16, 16}, true)
        val encrypted = ByteArray(16)
        var key = 0x1B
        var d = 0
        for (lane in 0..1) {
            var s = 15 - lane
            repeat(8) {
                encrypted[d] = (rawHeader[s].toInt() xor key).toByte()
                key = (key + 0x37) and 0xFF
                d += 1
                s -= 2
            }
        }
        val payload = ByteArray(32) { 0x5A }
        file.writeBytes(encrypted + payload)
    }

    /**
     * Builds a minimal synthetic PE32 image mapping the exact v1.00b virtual
     * addresses (`0x4a3e14`, `0x4ae5a0`, `0x4aea50`, `0x4af280`) with 60 unique
     * `se_XX.wav` records, 31 bullet rows, and valid camera planes.
     */
    private fun writeSyntheticTh12Exe(file: File, corruptSoundTable: Boolean = false) {
        val sectionVAddr = 0x000A0000
        val sectionRawPtr = 0x200
        val sectionSize = 0x20000
        val image = ByteArray(sectionRawPtr + sectionSize)
        val buf = ByteBuffer.wrap(image).order(ByteOrder.LITTLE_ENDIAN)

        // DOS header
        image[0] = 'M'.code.toByte()
        image[1] = 'Z'.code.toByte()
        buf.putInt(0x3C, 0x80)

        // PE header at 0x80
        buf.putInt(0x80, 0x00004550) // "PE\0\0"
        buf.putShort(0x80 + 6, 1)    // NumberOfSections
        buf.putShort(0x80 + 20, 0xE0) // SizeOfOptionalHeader

        // Section header at 0x80 + 24 + 0xE0 = 0x178
        val secOff = 0x80 + 24 + 0xE0
        ".rdata".toByteArray().copyInto(image, secOff)
        buf.putInt(secOff + 8, sectionSize)
        buf.putInt(secOff + 12, sectionVAddr)
        buf.putInt(secOff + 16, sectionSize)
        buf.putInt(secOff + 20, sectionRawPtr)

        fun vaToOff(va: Int): Int = sectionRawPtr + (va - 0x00400000 - sectionVAddr)

        // Camera planes at 0x4A3E14
        val camOff = vaToOff(0x004A3E14)
        buf.putFloat(camOff, 100f)
        buf.putFloat(camOff + 4, 10000f)

        // Bullet rows at 0x4AF280 (31 * 0xD0)
        val bulOff = vaToOff(0x004AF280)
        for (i in 0 until 31) {
            buf.putFloat(bulOff + i * 0xD0 + 4, 4.0f)
        }

        // Sound strings at 0x4B4000, records at 0x4AE5A0, pointer table at 0x4AEA50
        var strVa = 0x004B4000
        val soundsOff = vaToOff(0x004AE5A0)
        val ptrsOff = vaToOff(0x004AEA50)
        for (i in 0 until 60) {
            val name = if (corruptSoundTable && i == 7) "bad_sound.mp3" else "se_%02d.wav".format(i)
            val bytes = (name + "\u0000").toByteArray(Charsets.US_ASCII)
            bytes.copyInto(image, vaToOff(strVa))
            buf.putInt(soundsOff + i * 20, strVa)
            buf.putInt(soundsOff + i * 20 + 4, i)
            buf.putInt(ptrsOff + i * 4, strVa)
            strVa += bytes.size
        }

        file.writeBytes(image)
    }

    @Test
    fun `folder planner requires both th12 dat and th12 exe`() {
        // Missing th12.exe -> MUST reject
        val missingExe = FolderImport.planForFolder(
            "th12",
            listOf(
                FolderImport.Candidate("th12.dat", "."),
                FolderImport.Candidate("thbgm.dat", ".")
            )
        )
        assertTrue(missingExe is FolderImport.Result.Rejection)
        assertTrue((missingExe as FolderImport.Result.Rejection).reason.contains("th12.exe"))

        // Missing th12.dat -> MUST reject
        val missingDat = FolderImport.planForFolder(
            "th12",
            listOf(FolderImport.Candidate("th12.exe", "."))
        )
        assertTrue(missingDat is FolderImport.Result.Rejection)
        assertTrue((missingDat as FolderImport.Result.Rejection).reason.contains("th12.dat"))

        // Both present + optional BGM in subfolder + fonts + save/cfg -> Ready
        val ready = FolderImport.planForFolder(
            "th12",
            listOf(
                FolderImport.Candidate("th12.dat", "."),
                FolderImport.Candidate("th12.exe", "."),
                FolderImport.Candidate("thbgm.dat", "BGM"),
                FolderImport.Candidate("msgothic.ttc", "."),
                FolderImport.Candidate("msmincho.ttc", "."),
                FolderImport.Candidate("scoreth12.dat", "."),
                FolderImport.Candidate("th12.cfg", ".")
            )
        )
        assertTrue(ready is FolderImport.Result.Ready)
        val plan = (ready as FolderImport.Result.Ready).plan
        assertEquals(7, plan.size)
        assertEquals("th12.dat", plan[0].targetName)
        assertTrue(plan[0].required)
        assertEquals("th12.exe", plan[1].targetName)
        assertTrue(plan[1].required)
        assertTrue(plan.any { it.targetName == "thbgm.dat" && !it.required && it.directory == "BGM" })
        assertTrue(plan.any { it.targetName == "msgothic.ttc" && !it.required })
        assertTrue(plan.any { it.targetName == "msmincho.ttc" && !it.required })
        assertTrue(plan.any { it.targetName == "scoreth12.dat" && !it.required })
        assertTrue(plan.any { it.targetName == "th12.cfg" && !it.required })
    }

    @Test
    fun `folder planner maps alternate th12e filenames onto canonical targets`() {
        val result = FolderImport.planForFolder(
            "th12",
            listOf(
                FolderImport.Candidate("th12e.dat", "."),
                FolderImport.Candidate("th12e.exe", ".")
            )
        )
        assertTrue(result is FolderImport.Result.Ready)
        val plan = (result as FolderImport.Result.Ready).plan
        assertEquals(listOf("th12.dat", "th12.exe"), plan.map { it.targetName })
        assertEquals(listOf("th12e.dat", "th12e.exe"), plan.map { it.sourceName })
    }

    @Test
    fun `install validation enforces valid th12 dat and th12 exe v100b`() {
        val dir = temp.newFolder("th12_valid")
        writeSyntheticTha1(File(dir, "th12.dat"))
        writeSyntheticTh12Exe(File(dir, "th12.exe"))

        // Valid without thbgm.dat or fonts -> Ready
        assertTrue(Th12InstallValidation.inspect(dir) is Th12InstallValidation.Outcome.Ready)
        assertTrue(Th12ImportRules.hasRequiredFiles(dir))
        assertFalse(Th12ImportRules.hasMusic(dir))

        // Corrupt th12.exe -> Rejected
        val badExeDir = temp.newFolder("th12_bad_exe")
        writeSyntheticTha1(File(badExeDir, "th12.dat"))
        writeSyntheticTh12Exe(File(badExeDir, "th12.exe"), corruptSoundTable = true)
        val badExeOutcome = Th12InstallValidation.inspect(badExeDir)
        assertTrue(badExeOutcome is Th12InstallValidation.Outcome.Rejected)
        assertTrue((badExeOutcome as Th12InstallValidation.Outcome.Rejected).reason.contains("v1.00b"))

        // Missing th12.exe -> Rejected
        val noExeDir = temp.newFolder("th12_no_exe")
        writeSyntheticTha1(File(noExeDir, "th12.dat"))
        assertTrue(Th12InstallValidation.inspect(noExeDir) is Th12InstallValidation.Outcome.Rejected)
        assertFalse(Th12ImportRules.hasRequiredFiles(noExeDir))

        // Corrupt font -> Rejected
        File(dir, "msgothic.ttc").writeText("not-a-font")
        assertTrue(Th12InstallValidation.inspect(dir) is Th12InstallValidation.Outcome.Rejected)
    }

    @Test
    fun `launch config error handoff and launch report game detection cover th12`() {
        val saveDir = temp.newFolder("th12_saves")
        assertNull(Th12LaunchConfig.consumeLastError(saveDir))
        File(saveDir, Th12LaunchConfig.LAST_ERROR_FILE).writeText("Missing th12.exe v1.00b\ndetails")
        val error = Th12LaunchConfig.consumeLastError(saveDir)
        assertEquals("Missing th12.exe v1.00b\ndetails", error)
        assertEquals("Missing th12.exe v1.00b", Th12LaunchConfig.headline(error!!))
        assertNull(Th12LaunchConfig.consumeLastError(saveDir))

        assertEquals("th12", LaunchReport.gameOf("TH12 could not start\n===================="))
    }
}
