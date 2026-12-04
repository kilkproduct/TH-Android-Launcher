package org.touhou.android

import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Validation of an imported or staged TH10 directory (`filesDir/games/th10`).
 *
 * Uses the native C++17 THA1/ZWAV validator (`libth06_validation.so`) on Android,
 * with a pure-JVM THA1/ZWAV header fallback for host unit tests.
 */
internal object Th10InstallValidation {
    private const val THA1_MAGIC = 0x31414854
    private const val CAPACITY_BIAS = 0x075BCD15
    private const val PACKED_LEN_BIAS = 0x3ADE68B1
    private const val COUNT_ADDEND = -0x08180754 // 0xF7E7F8AC
    private const val ZWAV_MAGIC = 0x5641575A

    sealed class Outcome {
        data object Ready : Outcome()
        data class Rejected(val reason: String) : Outcome()
    }

    /**
     * Inspects an installed or staged TH10 game directory.
     *
     * Requires a valid `th10.dat` (THA1). Missing `thbgm.dat` never blocks Play.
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
                "No TH10 game data is installed yet. Pick the folder containing th10.dat to import."
            )
        }
        val content = Th10ImportRules.contentFile(directory)
            ?: return Outcome.Rejected(
                "Missing TH10 game archive (th10.dat). Pick the folder containing your Touhou 10 game files."
            )
        if (!contentValidator(content)) {
            return Outcome.Rejected(
                "${content.name} is not a valid Touhou 10 (v1.00a) archive. Check that you selected " +
                    "th10.dat (THA1) from Touhou 10: Mountain of Faith."
            )
        }

        val font = directory.listFiles()
            ?.firstOrNull { it.isFile && it.name.equals(Th10ImportRules.FONT_FILE, ignoreCase = true) }
        if (font != null && !fontValidator(font)) {
            return Outcome.Rejected(
                "${font.name} is empty or not a valid TrueType/OpenType font file. Remove it or re-import a valid font."
            )
        }
        return Outcome.Ready
    }

    /** Validates a single TH10 content archive (`th10.dat`). */
    fun isValidContentFile(file: File): Boolean {
        if (!file.isFile || file.length() < 17L) return false
        if (Th10Native.isAvailable()) {
            return Th10Native.isValidContentArchive(file.absolutePath)
        }
        return hasValidTha1HeaderJvm(file)
    }

    /** Validates a single TH10 BGM archive (`thbgm.dat`). */
    fun isValidBgmFile(file: File): Boolean {
        if (!file.isFile || file.length() <= 16L) return false
        if (Th10Native.isAvailable()) {
            return Th10Native.isValidBgmArchive(file.absolutePath)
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

    internal fun hasValidTha1HeaderJvm(file: File): Boolean {
        val length = file.length()
        if (!file.isFile || length < 17L) return false
        val head = readHead(file, 16) ?: return false
        if (head.size < 16) return false
        val decrypted = decryptTha1Header16(head)
        val buf = ByteBuffer.wrap(decrypted).order(ByteOrder.LITTLE_ENDIAN)
        val magic = buf.int
        if (magic != THA1_MAGIC) return false
        val capacity = (buf.int - CAPACITY_BIAS).toLong() and 0xFFFFFFFFL
        val packedLen = (buf.int - PACKED_LEN_BIAS).toLong() and 0xFFFFFFFFL
        val count = (buf.int + COUNT_ADDEND).toLong() and 0xFFFFFFFFL
        return count in 1L..100_000L &&
            capacity in 16L..(64L * 1024L * 1024L) &&
            packedLen in 1L..(16L * 1024L * 1024L) &&
            packedLen <= length - 16L
    }

    internal fun hasValidBgmHeaderJvm(file: File): Boolean {
        val length = file.length()
        if (!file.isFile || length <= 16L) return false
        val head = readHead(file, 16) ?: return false
        if (head.size < 16) return false
        val magic = ByteBuffer.wrap(head, 0, 4).order(ByteOrder.LITTLE_ENDIAN).int
        return magic == ZWAV_MAGIC
    }

    /** Mirrors th10::transform_resource(header, 16, 0x1b, 0x37, 16, 16, false). */
    private fun decryptTha1Header16(src: ByteArray): ByteArray {
        val out = ByteArray(16)
        var key = 0x1B
        var s = 0
        for (lane in 0..1) {
            var d = 15 - lane
            repeat(8) {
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
            val bytes = ByteArray(count)
            raf.readFully(bytes)
            bytes
        }
    } catch (_: Exception) {
        null
    }
}
