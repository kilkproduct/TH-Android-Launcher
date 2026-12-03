package org.touhou.android

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

class Th09InstallValidationTest {

    @get:Rule
    val tempDir = TemporaryFolder()

    private fun encryptPbgzHeader12(plain: ByteArray): ByteArray {
        val out = ByteArray(12)
        var key = 0x1B
        var s = 0
        for (half in 0..1) {
            var d = 11 - half
            repeat(6) {
                out[s] = (plain[d].toInt() xor key).toByte()
                key = (key + 0x37) and 0xFF
                s += 1
                d -= 2
            }
        }
        return out
    }

    private fun writeSyntheticPbgz(file: File) {
        val plain = ByteBuffer.allocate(12).order(ByteOrder.LITTLE_ENDIAN)
            .putInt(3 + 123456)
            .putInt(48 + 345678)
            .putInt(64 + 567891)
            .array()
        val enc = encryptPbgzHeader12(plain)
        val bytes = ByteArray(96)
        bytes[0] = 'P'.code.toByte()
        bytes[1] = 'B'.code.toByte()
        bytes[2] = 'G'.code.toByte()
        bytes[3] = 'Z'.code.toByte()
        System.arraycopy(enc, 0, bytes, 4, 12)
        file.writeBytes(bytes)
    }

    @Test
    fun `accepts valid synthetic PBGZ th09 dat and ZWAV thbgm dat`() {
        val dir = tempDir.newFolder("th09-valid")
        val dat = File(dir, "th09.dat")
        writeSyntheticPbgz(dat)

        val bgm = File(dir, "thbgm.dat")
        val zwav = ByteArray(64)
        zwav[0] = 'Z'.code.toByte()
        zwav[1] = 'W'.code.toByte()
        zwav[2] = 'A'.code.toByte()
        zwav[3] = 'V'.code.toByte()
        bgm.writeBytes(zwav)

        assertTrue(Th09InstallValidation.hasValidPbgzHeaderJvm(dat))
        assertTrue(Th09InstallValidation.hasValidBgmHeaderJvm(bgm))
        assertTrue(Th09InstallValidation.inspect(dir) is Th09InstallValidation.Outcome.Ready)
    }

    @Test
    fun `rejects missing corrupt or non-PBGZ archive and corrupt optional font`() {
        val missingDir = File(tempDir.root, "does-not-exist")
        assertTrue(Th09InstallValidation.inspect(missingDir) is Th09InstallValidation.Outcome.Rejected)

        val badDir = tempDir.newFolder("th09-bad")
        val junk = File(badDir, "th09.dat")
        junk.writeBytes("NOT_AN_ARCHIVE_123456".toByteArray())
        assertFalse(Th09InstallValidation.hasValidPbgzHeaderJvm(junk))
        assertTrue(Th09InstallValidation.inspect(badDir) is Th09InstallValidation.Outcome.Rejected)

        // Valid archive + corrupt font must be rejected cleanly.
        val badFontDir = tempDir.newFolder("th09-bad-font")
        writeSyntheticPbgz(File(badFontDir, "th09.dat"))
        File(badFontDir, "msgothic.ttc").writeBytes("JUNK".toByteArray())
        assertTrue(Th09InstallValidation.inspect(badFontDir) is Th09InstallValidation.Outcome.Rejected)

        // Valid archive + valid sfnt font passes.
        File(badFontDir, "msgothic.ttc").writeBytes(byteArrayOf('t'.code.toByte(), 't'.code.toByte(), 'c'.code.toByte(), 'f'.code.toByte(), 0, 1, 0, 0))
        assertTrue(Th09InstallValidation.inspect(badFontDir) is Th09InstallValidation.Outcome.Ready)
    }
}
