package org.touhou.android

import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Validation of an imported or staged TH12 directory (`filesDir/games/th12`).
 *
 * Uses the native C++20 THA1 / PE v1.00b / ZWAV validator (`libth06_validation.so`)
 * on Android, with a pure-JVM fallback for host unit tests.
 */
internal object Th12InstallValidation {
    private const val THA1_MAGIC = 0x31414854
    private const val CAPACITY_BIAS = 123456789 // 0x075BCD15
    private const val PACKED_LEN_BIAS = 987654321 // 0x3ADE68B1
    private const val COUNT_BIAS = 135792468 // 0x08180754
    private const val ZWAV_MAGIC = 0x5641575A
    private const val PE_MAGIC = 0x00004550
    private const val IMAGE_BASE = 0x00400000L
    private const val VA_SOUNDS = 0x004AE5A0L
    private const val VA_SOUND_PTRS = 0x004AEA50L
    private const val VA_BULLETS = 0x004AF280L
    private const val VA_CAMERA_PLANES = 0x004A3E14L
    private const val SOUND_COUNT = 60
    private const val BULLET_COUNT = 31

    sealed class Outcome {
        data object Ready : Outcome()
        data class Rejected(val reason: String) : Outcome()
    }

    /**
     * Inspects an installed or staged TH12 game directory.
     *
     * Requires BOTH a valid `th12.dat` (THA1) AND a valid `th12.exe` (v1.00b).
     * Missing `thbgm.dat` never blocks Play. Rejects a corrupt `msgothic.ttc`
     * or `msmincho.ttc` if present (absence is fine because the app supplies
     * the bundled M PLUS 1p Japanese font).
     */
    fun inspect(
        directory: File,
        contentValidator: (File) -> Boolean = ::isValidContentFile,
        executableValidator: (File) -> Boolean = ::isValidExecutableFile,
        fontValidator: (File) -> Boolean = ::isValidFontFile
    ): Outcome {
        if (!directory.isDirectory) {
            return Outcome.Rejected(
                "No Touhou 12 game files are imported yet. Import your game files folder to play."
            )
        }
        val content = Th12ImportRules.contentFile(directory)
            ?: return Outcome.Rejected(
                "Missing th12.dat. Import the folder containing your Touhou 12 game files."
            )
        if (!contentValidator(content)) {
            return Outcome.Rejected(
                "${content.name} is not a valid Touhou 12 (v1.00b) archive. Check that you selected " +
                    "your Touhou 12: Undefined Fantastic Object game files."
            )
        }
        val executable = Th12ImportRules.executableFile(directory)
            ?: return Outcome.Rejected(
                "Missing th12.exe (v1.00b). Touhou 12 requires both th12.dat and th12.exe."
            )
        if (!executableValidator(executable)) {
            return Outcome.Rejected(
                "${executable.name} is not a valid Touhou 12 v1.00b executable. Update or select " +
                    "the original Touhou 12 v1.00b game files."
            )
        }

        val fonts = directory.listFiles()
            ?.filter { it.isFile && Th12ImportRules.isAnyFontName(it.name) }
            .orEmpty()
        for (font in fonts) {
            if (!fontValidator(font)) {
                return Outcome.Rejected(
                    "${font.name} is empty or not a valid TrueType/OpenType font file. Remove it or re-import a valid font."
                )
            }
        }
        return Outcome.Ready
    }

    /** Validates a single TH12 content archive (`th12.dat`). */
    fun isValidContentFile(file: File): Boolean {
        if (!file.isFile || file.length() < 17L) return false
        if (Th12Native.isAvailable()) {
            return Th12Native.isValidContentArchive(file.absolutePath)
        }
        return hasValidTha1HeaderJvm(file)
    }

    /** Validates a single TH12 v1.00b executable (`th12.exe`). */
    fun isValidExecutableFile(file: File): Boolean {
        if (!file.isFile || file.length() < 0x100L) return false
        if (Th12Native.isAvailable()) {
            return Th12Native.isValidExecutable(file.absolutePath)
        }
        return hasValidTh12ExecutableJvm(file)
    }

    /** Validates a single TH12 BGM archive (`thbgm.dat`). */
    fun isValidBgmFile(file: File): Boolean {
        if (!file.isFile || file.length() <= 16L) return false
        if (Th12Native.isAvailable()) {
            return Th12Native.isValidBgmArchive(file.absolutePath)
        }
        return hasValidBgmHeaderJvm(file)
    }

    /** Validates an optional font file (`msgothic.ttc` or `msmincho.ttc`). */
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
        val count = (buf.int - COUNT_BIAS).toLong() and 0xFFFFFFFFL
        return count in 1L..100_000L &&
            capacity in 16L..(64L * 1024L * 1024L) &&
            packedLen in 1L..(16L * 1024L * 1024L) &&
            packedLen <= length - 16L
    }

    /**
     * Pure-JVM PE32 v1.00b table verifier mirroring `th12_archive_validator.cpp`.
     * Verifies `MZ`, `PE\0\0`, section mapping of bullet/sound/camera-plane VAs,
     * and the 60 sound records (`se_*.wav` names and unique IDs).
     */
    internal fun hasValidTh12ExecutableJvm(file: File): Boolean {
        if (!file.isFile || file.length() < 0x100L || file.length() > 64L * 1024L * 1024L) return false
        val bytes = runCatching { file.readBytes() }.getOrNull() ?: return false
        if (bytes.size < 0x100 || bytes[0].toInt() != 'M'.code || bytes[1].toInt() != 'Z'.code) {
            return false
        }
        val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        val peOffset = buf.getInt(0x3C)
        if (peOffset < 0 || peOffset + 24 > bytes.size) return false
        if (buf.getInt(peOffset) != PE_MAGIC) return false
        val sectionCount = buf.getShort(peOffset + 6).toInt() and 0xFFFF
        val optSize = buf.getShort(peOffset + 20).toInt() and 0xFFFF
        val secTable = peOffset + 24 + optSize
        if (sectionCount == 0 || sectionCount > 64 || secTable + sectionCount * 40 > bytes.size) {
            return false
        }

        fun vaToOffset(va: Long, need: Int): Int? {
            if (va < IMAGE_BASE) return null
            val rva = va - IMAGE_BASE
            for (i in 0 until sectionCount) {
                val off = secTable + i * 40
                val vSize = buf.getInt(off + 8).toLong() and 0xFFFFFFFFL
                val vAddr = buf.getInt(off + 12).toLong() and 0xFFFFFFFFL
                val rawSize = buf.getInt(off + 16).toLong() and 0xFFFFFFFFL
                val rawPtr = buf.getInt(off + 20).toLong() and 0xFFFFFFFFL
                val span = maxOf(vSize, rawSize)
                if (rva >= vAddr && rva < vAddr + span) {
                    val delta = rva - vAddr
                    if (delta + need > rawSize) return null
                    val fileOff = rawPtr + delta
                    if (fileOff < 0 || fileOff + need > bytes.size) return null
                    return fileOff.toInt()
                }
            }
            return null
        }

        // Verify bullet table, camera planes, sound records, and sound pointer table map cleanly.
        val bulletsOff = vaToOffset(VA_BULLETS, BULLET_COUNT * 0xD0) ?: return false
        val camOff = vaToOffset(VA_CAMERA_PLANES, 8) ?: return false
        val soundsOff = vaToOffset(VA_SOUNDS, SOUND_COUNT * 20) ?: return false
        val ptrsOff = vaToOffset(VA_SOUND_PTRS, SOUND_COUNT * 4) ?: return false

        val nearPlane = buf.getFloat(camOff)
        val farPlane = buf.getFloat(camOff + 4)
        if (!nearPlane.isFinite() || !farPlane.isFinite() || nearPlane <= 0f || farPlane <= nearPlane) {
            return false
        }
        // Check first bullet row has plausible finite radius / dims
        val radius = buf.getFloat(bulletsOff + 4)
        if (!radius.isFinite() || radius < 0f || radius > 1000f) return false

        val seenIds = HashSet<Int>(SOUND_COUNT)
        for (i in 0 until SOUND_COUNT) {
            val recOff = soundsOff + i * 20
            val strVa = buf.getInt(recOff).toLong() and 0xFFFFFFFFL
            val id = buf.getInt(recOff + 4)
            if (id < 0 || id > 0x100 || !seenIds.add(id)) return false
            val strOff = vaToOffset(strVa, 4) ?: return false
            var len = 0
            while (strOff + len < bytes.size && bytes[strOff + len].toInt() != 0 && len < 64) {
                len += 1
            }
            if (len < 7 || strOff + len >= bytes.size) return false
            val name = String(bytes, strOff, len, Charsets.US_ASCII)
            if (!name.startsWith("se_") || !name.endsWith(".wav")) return false
            val ptrVa = buf.getInt(ptrsOff + i * 4).toLong() and 0xFFFFFFFFL
            if (ptrVa != strVa) return false
        }
        return true
    }

    internal fun hasValidBgmHeaderJvm(file: File): Boolean {
        val length = file.length()
        if (!file.isFile || length <= 16L) return false
        val head = readHead(file, 16) ?: return false
        if (head.size < 16) return false
        val magic = ByteBuffer.wrap(head, 0, 4).order(ByteOrder.LITTLE_ENDIAN).int
        return magic == ZWAV_MAGIC
    }

    /** Mirrors th12::resource_crypt(header, 16, {0x1b, 0x37, 16, 16}, false). */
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
