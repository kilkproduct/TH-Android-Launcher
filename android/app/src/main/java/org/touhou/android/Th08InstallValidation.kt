package org.touhou.android

import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Validation of an imported or staged TH08 directory (`filesDir/games/th08`).
 *
 * Uses the native C++17 PBGZ/T8PK/ZWAV validator when running on Android, and
 * falls back to an exact JVM header preflight when running pure JVM unit tests.
 */
internal object Th08InstallValidation {
    private const val COUNT_BIAS = 123456
    private const val TABLE_OFF_BIAS = 345678
    private const val TABLE_SIZE_BIAS = 567891

    private const val T8PK_VERSION = 1
    private const val T8PK_KIND_CONTENT = 1
    private const val T8PK_KIND_BGM = 2

    private const val ZWAV_MAGIC = 0x5641575A
    private const val TH08_BGM_VERSION = 1
    private const val TH08_BGM_FORMAT = 0x800

    sealed class Outcome {
        data object Ready : Outcome()
        data class Rejected(val reason: String) : Outcome()
    }

    /**
     * Inspects an installed or staged TH08 game directory.
     *
     * Requires a valid `th08.dat` (PBGZ) or `th08.pak` (T8PK content).
     * Rejects a corrupt `msgothic.ttc` if present (absence is fine because the
     * app supplies a bundled Japanese font and Android has CJK fallback fonts).
     * Missing music never blocks Play.
     */
    fun inspect(
        directory: File,
        contentValidator: (File) -> Boolean = ::isValidContentFile,
        fontValidator: (File) -> Boolean = ::isValidFontFile
    ): Outcome {
        if (!directory.isDirectory) {
            return Outcome.Rejected("No TH08 game data is installed yet. Select th08.dat (or th08.pak) to import.")
        }
        val content = Th08ImportRules.contentFile(directory)
            ?: return Outcome.Rejected(
                "Missing TH08 game archive (th08.dat or th08.pak). Select your Touhou 8 game files or folder."
            )
        if (!contentValidator(content)) {
            return Outcome.Rejected(
                "${content.name} is not a valid Touhou 8 (v1.00d) archive. Check that you selected " +
                    "th08.dat (PBGZ) or th08.pak from Touhou 8: Imperishable Night."
            )
        }

        val font = directory.listFiles()
            ?.firstOrNull { it.isFile && it.name.equals(Th08ImportRules.FONT_FILE, ignoreCase = true) }
        if (font != null && !fontValidator(font)) {
            return Outcome.Rejected(
                "${font.name} is empty or not a valid TrueType/OpenType font file. Remove it or re-import a valid font."
            )
        }
        return Outcome.Ready
    }

    /** Validates a single TH08 content file (`th08.dat` or `th08.pak`). */
    fun isValidContentFile(file: File): Boolean {
        if (!file.isFile || file.length() < 16L) return false
        if (Th08Native.isAvailable()) {
            return Th08Native.isValidContentArchive(file.absolutePath)
        }
        return hasValidContentHeaderJvm(file)
    }

    /** Validates a single TH08 BGM file (`thbgm.dat` or `thbgm.pak`). */
    fun isValidBgmFile(file: File): Boolean {
        if (!file.isFile || file.length() < 16L) return false
        if (Th08Native.isAvailable()) {
            return Th08Native.isValidBgmArchive(file.absolutePath)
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

    /**
     * Pure-JVM header check used in host unit tests (when `libth06_validation.so`
     * is not loaded) and mirroring the native PBGZ / T8PK header rules.
     */
    internal fun hasValidContentHeaderJvm(file: File): Boolean {
        val length = file.length()
        if (!file.isFile || length < 16L) return false
        val head = readHead(file, 32) ?: return false
        if (head.size >= 16 && head[0] == 'P'.code.toByte() && head[1] == 'B'.code.toByte() &&
            head[2] == 'G'.code.toByte() && head[3] == 'Z'.code.toByte()
        ) {
            val decrypted = decryptPbgzHeader12(head.copyOfRange(4, 16))
            val buf = ByteBuffer.wrap(decrypted).order(ByteOrder.LITTLE_ENDIAN)
            val count = buf.int - COUNT_BIAS
            val tableOff = (buf.int - TABLE_OFF_BIAS).toLong() and 0xFFFFFFFFL
            val tableSize = (buf.int - TABLE_SIZE_BIAS).toLong() and 0xFFFFFFFFL
            return count in 1..100_000 &&
                tableOff in 16L until length &&
                tableSize in 1L..(64L * 1024L * 1024L)
        }
        if (head.size >= 32 && head[0] == 'T'.code.toByte() && head[1] == '8'.code.toByte() &&
            head[2] == 'P'.code.toByte() && head[3] == 'K'.code.toByte()
        ) {
            return isValidT8pkHeader(head, length, T8PK_KIND_CONTENT)
        }
        return false
    }

    /** Pure-JVM BGM header check (`ZWAV` v1 `0x800` or `T8PK` v1 kind 2). */
    internal fun hasValidBgmHeaderJvm(file: File): Boolean {
        val length = file.length()
        if (!file.isFile || length < 16L) return false
        val head = readHead(file, 32) ?: return false
        if (head.size >= 32 && head[0] == 'T'.code.toByte() && head[1] == '8'.code.toByte() &&
            head[2] == 'P'.code.toByte() && head[3] == 'K'.code.toByte()
        ) {
            return isValidT8pkHeader(head, length, T8PK_KIND_BGM)
        }
        if (head.size < 16) return false
        val buf = ByteBuffer.wrap(head, 0, 16).order(ByteOrder.LITTLE_ENDIAN)
        val magic = buf.int
        val version = buf.int
        val format = buf.int
        return magic == ZWAV_MAGIC && version == TH08_BGM_VERSION && format == TH08_BGM_FORMAT
    }

    private fun isValidT8pkHeader(head: ByteArray, fileLength: Long, expectedKind: Int): Boolean {
        val buf = ByteBuffer.wrap(head, 4, 20).order(ByteOrder.LITTLE_ENDIAN)
        val version = buf.int
        val kind = buf.int
        val manifestLen = buf.int.toLong() and 0xFFFFFFFFL
        val manifestOff = buf.long
        if (version != T8PK_VERSION || kind != expectedKind) return false
        if (manifestLen <= 0L || manifestOff < 32L) return false
        return manifestOff <= fileLength && manifestLen <= fileLength - manifestOff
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
