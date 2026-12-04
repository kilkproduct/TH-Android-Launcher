package org.touhou.android

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Pure-JVM synthetic-data tests for TH08 archive and install validation.
 */
class Th08InstallValidationTest {

    @get:Rule
    val temp = TemporaryFolder()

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

    private fun syntheticPbgz(count: Int = 5, tableOff: Int = 0x40, tableSize: Int = 0x80): ByteArray {
        val plain = ByteBuffer.allocate(12).order(ByteOrder.LITTLE_ENDIAN)
            .putInt(count + 123456)
            .putInt(tableOff + 345678)
            .putInt(tableSize + 567891)
            .array()
        val enc = encryptPbgzHeader12(plain)
        return "PBGZ".toByteArray(Charsets.US_ASCII) + enc + ByteArray(0x80)
    }

    private fun syntheticT8pk(
        kind: Int,
        version: Int = 1,
        manifestOff: Long = 40L,
        manifestLen: Int = 16,
        totalSize: Int = 64
    ): ByteArray {
        val buf = ByteBuffer.allocate(totalSize).order(ByteOrder.LITTLE_ENDIAN)
        buf.put("T8PK".toByteArray(Charsets.US_ASCII))
        buf.putInt(version)
        buf.putInt(kind)
        buf.putInt(manifestLen)
        buf.putLong(manifestOff)
        buf.putLong(0x0102030405060708L)
        return buf.array()
    }

    private fun syntheticZwav(version: Int, format: Int): ByteArray =
        ByteBuffer.allocate(16).order(ByteOrder.LITTLE_ENDIAN)
            .putInt(0x5641575A)
            .putInt(version)
            .putInt(format)
            .putInt(0)
            .array()

    @Test
    fun `accepts valid synthetic PBGZ th08 dat without font or music`() {
        val dir = temp.newFolder("valid-pbgz")
        File(dir, "th08.dat").writeBytes(syntheticPbgz())
        assertEquals(Th08InstallValidation.Outcome.Ready, Th08InstallValidation.inspect(dir))
    }

    @Test
    fun `accepts valid synthetic T8PK th08 pak`() {
        val dir = temp.newFolder("valid-pak")
        File(dir, "th08.pak").writeBytes(syntheticT8pk(kind = 1))
        assertEquals(Th08InstallValidation.Outcome.Ready, Th08InstallValidation.inspect(dir))
    }

    @Test
    fun `rejects PBG4 th07 archive renamed as th08 dat`() {
        val dir = temp.newFolder("wrong-game")
        File(dir, "th08.dat").writeBytes("PBG4".toByteArray(Charsets.US_ASCII) + ByteArray(64))
        val outcome = Th08InstallValidation.inspect(dir)
        assertTrue(outcome is Th08InstallValidation.Outcome.Rejected)
        assertTrue((outcome as Th08InstallValidation.Outcome.Rejected).reason.contains("th08.dat"))
    }

    @Test
    fun `rejects bgm pak renamed as content pak`() {
        val dir = temp.newFolder("wrong-kind")
        File(dir, "th08.pak").writeBytes(syntheticT8pk(kind = 2))
        assertTrue(Th08InstallValidation.inspect(dir) is Th08InstallValidation.Outcome.Rejected)
    }

    @Test
    fun `rejects corrupt font file when present`() {
        val dir = temp.newFolder("bad-font")
        File(dir, "th08.dat").writeBytes(syntheticPbgz())
        File(dir, "msgothic.ttc").writeBytes("NOTAFONT".toByteArray(Charsets.US_ASCII))
        val outcome = Th08InstallValidation.inspect(dir)
        assertTrue(outcome is Th08InstallValidation.Outcome.Rejected)
        assertTrue((outcome as Th08InstallValidation.Outcome.Rejected).reason.contains("msgothic.ttc"))
    }

    @Test
    fun `validates TH08 ZWAV 0x800 and T8PK bgm archives and rejects TH07 0x700`() {
        val th08Bgm = temp.newFile("th08-thbgm.dat").apply { writeBytes(syntheticZwav(1, 0x800)) }
        val th07Bgm = temp.newFile("th07-thbgm.dat").apply { writeBytes(syntheticZwav(1, 0x700)) }
        val bgmPak = temp.newFile("thbgm.pak").apply { writeBytes(syntheticT8pk(kind = 2)) }
        val contentPak = temp.newFile("th08.pak").apply { writeBytes(syntheticT8pk(kind = 1)) }

        assertTrue(Th08InstallValidation.hasValidBgmHeaderJvm(th08Bgm))
        assertTrue(Th08InstallValidation.hasValidBgmHeaderJvm(bgmPak))
        assertFalse(Th08InstallValidation.hasValidBgmHeaderJvm(th07Bgm))
        assertFalse(Th08InstallValidation.hasValidBgmHeaderJvm(contentPak))
    }
}
