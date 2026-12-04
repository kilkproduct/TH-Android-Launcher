package org.touhou.android

import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Validation of an imported or staged TH13 directory (`filesDir/games/th13`).
 *
 * Uses the native C++17 THA1/ZWAV validator (`libth06_validation.so`) on Android,
 * with a pure-JVM THA1/ZWAV header fallback for host unit tests.
 */
internal object Th13InstallValidation {
    private const val THA1_MAGIC = 0x31414854
    private const val ZWAV_MAGIC = 0x5641575A
    private const val COUNT_BIAS = 123456
    private const val OFFSET_BIAS = 345678
    private const val SIZE_BIAS = 567891
    private const val HEADER_KEY = 0x1B
    private const val HEADER_STEP = 0x37

    sealed class Outcome {
        data object Ready : Outcome()
        data class Rejected(val reason: String) : Outcome()
    }

    fun inspect(
        directory: File,
        contentValidator: (File) -> Boolean = ::isValidContentFile,
        fontValidator: (File) -> Boolean = ::isValidFontFile
    ): Outcome {
        if (!directory.isDirectory) {
            return Outcome.Rejected(
                "No TH13 game data is installed yet. Pick the folder containing th13.dat to import."
            )
        }
        val content = Th13ImportRules.contentFile(directory)
            ?: return Outcome.Rejected(
                "Missing TH13 game archive (th13.dat). Pick the folder containing your Touhou 13 game files."
            )
        if (!contentValidator(content)) {
            return Outcome.Rejected(
                "${content.name} is not a valid Touhou 13 (v1.00c) archive. Check that you selected " +
                    "th13.dat (THA1) from Touhou 13: Ten Desires."
            )
        }

        val font = directory.listFiles()
            ?.firstOrNull { it.isFile && it.name.equals(Th13ImportRules.FONT_FILE, ignoreCase = true) }
        if (font != null && !fontValidator(font)) {
            return Outcome.Rejected(
                "${font.name} is empty or not a valid TrueType/OpenType font file. Remove it or re-import a valid font."
            )
        }
        return Outcome.Ready
    }

    fun isValidContentFile(file: File): Boolean {
        if (!file.isFile || file.length() < 16L) return false
        if (Th13Native.isAvailable()) {
            return Th13Native.isValidContentArchive(file.absolutePath)
        }
        return hasValidTha1HeaderJvm(file)
    }

    fun isValidBgmFile(file: File): Boolean {
        if (!file.isFile || file.length() <= 16L) return false
        if (Th13Native.isAvailable()) {
            return Th13Native.isValidBgmArchive(file.absolutePath)
        }
        return hasValidBgmHeaderJvm(file)
    }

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

    /** Pure-JVM THA1 structural header check for host unit tests without JNI. */
    internal fun hasValidTha1HeaderJvm(file: File): Boolean {
        val size = file.length()
        if (size < 16L) return false
        return try {
            RandomAccessFile(file, "r").use { raf ->
                val raw = ByteArray(16)
                if (raf.read(raw) != 16) return false
                val dec = decryptHeaderBlock(raw)
                val buf = ByteBuffer.wrap(dec).order(ByteOrder.LITTLE_ENDIAN)
                val magic = buf.int
                val decompLen = buf.int - COUNT_BIAS
                val compLen = buf.int - OFFSET_BIAS
                val entryCount = buf.int - SIZE_BIAS
                if (magic != THA1_MAGIC) return false
                if (entryCount <= 0 || entryCount > 65536) return false
                if (compLen <= 0 || decompLen <= 0) return false
                val dirOffset = size - compLen.toLong()
                dirOffset >= 16L && dirOffset < size
            }
        } catch (_: Exception) {
            false
        }
    }

    internal fun hasValidBgmHeaderJvm(file: File): Boolean {
        val size = file.length()
        if (size <= 16L) return false
        return try {
            RandomAccessFile(file, "r").use { raf ->
                val raw = ByteArray(16)
                if (raf.read(raw) != 16) return false
                val buf = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN)
                val magic = buf.int
                val version = buf.int
                val headerSize = buf.int
                magic == ZWAV_MAGIC && version >= 1 && headerSize >= 16 && headerSize.toLong() <= size
            }
        } catch (_: Exception) {
            false
        }
    }

    private fun decryptHeaderBlock(src: ByteArray): ByteArray {
        val out = ByteArray(src.size)
        var k = HEADER_KEY
        var i = 0
        while (i < src.size) {
            val b0 = src[i].toInt() and 0xFF
            val b1 = if (i + 1 < src.size) src[i + 1].toInt() and 0xFF else 0
            out[i] = (b0 xor k).toByte()
            k = (k + HEADER_STEP) and 0xFF
            if (i + 1 < src.size) {
                out[i + 1] = (b1 xor k).toByte()
                k = (k + HEADER_STEP) and 0xFF
            }
            i += 2
        }
        return out
    }
}
