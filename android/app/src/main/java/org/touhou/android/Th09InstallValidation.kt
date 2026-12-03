package org.touhou.android

import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Validation of an imported or staged TH09 directory (`filesDir/games/th09`).
 *
 * Uses the native C++17 PBGZ/ZWAV validator (`libth06_validation.so`) on Android,
 * with a pure-JVM PBGZ/ZWAV header fallback for host unit tests.
 */
internal object Th09InstallValidation {
    private const val COUNT_BIAS = 123456
    private const val TABLE_OFF_BIAS = 345678
    private const val TABLE_SIZE_BIAS = 567891
    private const val ZWAV_MAGIC = 0x5641575A

    sealed class Outcome {
        data object Ready : Outcome()
        data class Rejected(val reason: String) : Outcome()
    }

    /**
     * Inspects an installed or staged TH09 game directory.
     *
     * Requires a valid `th09.dat` (PBGZ). Missing `thbgm.dat` never blocks Play.
     * Rejects a corrupt `msgothic.ttc` if present (absence is fine because the app
     * supplies the bundled M PLUS 1p Japanese font).
     */
    fun inspect(
        directory: File,
        contentValidator: (File) -> Boolean = ::isValidContentFile,
        fontValidator: (File) -> Boolean = ::isValidFontFile
    ): Outcome {
        if (!directory.isDirectory) {
            return Outcome.Rejected(
                "No TH09 game data is installed yet. Pick the folder containing th09.dat to import."
            )
        }
        val content = Th09ImportRules.contentFile(directory)
            ?: return Outcome.Rejected(
                "Missing TH09 game archive (th09.dat). Pick the folder containing your Touhou 9 game files."
            )
        if (!contentValidator(content)) {
            return Outcome.Rejected(
                "${content.name} is not a valid Touhou 9 (v1.50a) archive. Check that you selected " +
                    "th09.dat (PBGZ) from Touhou 9: Phantasmagoria of Flower View."
            )
        }

        val font = directory.listFiles()
            ?.firstOrNull { it.isFile && it.name.equals(Th09ImportRules.FONT_FILE, ignoreCase = true) }
        if (font != null && !fontValidator(font)) {
            return Outcome.Rejected(
                "${font.name} is empty or not a valid TrueType/OpenType font file. Remove it or re-import a valid font."
            )
        }
        return Outcome.Ready
    }

    /** Validates a single TH09 content archive (`th09.dat`). */
    fun isValidContentFile(file: File): Boolean {
        if (!file.isFile || file.length() < 16L) return false
        if (Th09Native.isAvailable()) {
            return Th09Native.isValidContentArchive(file.absolutePath)
        }
        return hasValidPbgzHeaderJvm(file)
    }

    /** Validates a single TH09 BGM archive (`thbgm.dat`). */
    fun isValidBgmFile(file: File): Boolean {
        if (!file.isFile || file.length() <= 16L) return false
        if (Th09Native.isAvailable()) {
            return Th09Native.isValidBgmArchive(file.absolutePath)
        }
        return hasValidBgmHeaderJvm(file)
    }

    /** Validates an optional font file (`msgothic.ttc`). */
    fun isValidFontFile(file: File): Boolean {
        if (!file.isFile || file.length() < 4L) return false
        val header = ByteArray(4)
        return try {
            file.inputStream().use { input ->
                input.read(header) == 4 && FontInstallRules.looksLikeFont(header)
            }
        } catch (_: Exception) {
            false
        }
    }

    internal fun hasValidPbgzHeaderJvm(file: File): Boolean {
        val length = file.length()
        if (!file.isFile || length < 16L) return false
        val head = readHead(file, 16) ?: return false
        if (head.size < 16 || head[0] != 'P'.code.toByte() || head[1] != 'B'.code.toByte() ||
            head[2] != 'G'.code.toByte() || head[3] != 'Z'.code.toByte()
        ) {
            return false
        }
        val decrypted = decryptPbgzHeader12(head.copyOfRange(4, 16))
        val buf = ByteBuffer.wrap(decrypted).order(ByteOrder.LITTLE_ENDIAN)
        val count = buf.int - COUNT_BIAS
        val tableOff = (buf.int - TABLE_OFF_BIAS).toLong() and 0xFFFFFFFFL
        val tableSize = (buf.int - TABLE_SIZE_BIAS).toLong() and 0xFFFFFFFFL
        return count in 1..100_000 &&
            tableOff in 16L until length &&
            tableSize in 1L..(64L * 1024L * 1024L)
    }

    internal fun hasValidBgmHeaderJvm(file: File): Boolean {
        val length = file.length()
        if (!file.isFile || length <= 16L) return false
        val head = readHead(file, 16) ?: return false
        if (head.size < 16) return false
        val magic = ByteBuffer.wrap(head, 0, 4).order(ByteOrder.LITTLE_ENDIAN).int
        return magic == ZWAV_MAGIC
    }

    private fun decryptPbgzHeader12(src: ByteArray): ByteArray {
        val out = ByteArray(12)
        var key = 0x1B
        var s = 0
        for (half in 0..1) {
            var d = 11 - half
            repeat(6) {
                out[d] = (src[s].toInt() xor key).toByte()
                key = (key + 0x37) and 0xFF
                s += 1
                d -= 2
            }
        }
        return out
    }

    private fun readHead(file: File, maxBytes: Int): ByteArray? = try {
        RandomAccessFile(file, "r").use { raf ->
            val count = minOf(maxBytes.toLong(), raf.length()).toInt()
            val buf = ByteArray(count)
            raf.readFully(buf)
            buf
        }
    } catch (_: Exception) {
        null
    }
}
