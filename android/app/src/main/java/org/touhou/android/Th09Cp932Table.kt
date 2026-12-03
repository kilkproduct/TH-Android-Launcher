package org.touhou.android

import java.io.File
import java.nio.charset.Charset

/**
 * Generates the deterministic 131,072-byte CP932 (Shift-JIS / Windows-31J) ->
 * UTF-16LE lookup table (`cp932.bin`) read by `th09_android_font.cpp`.
 *
 * Building this table from the JVM/Android runtime's built-in `MS932` charset
 * avoids bundling any external table binary while guaranteeing exact Japanese
 * Shift-JIS glyph mapping for dialogue, spell cards, menus, and music comments.
 */
internal object Th09Cp932Table {
    const val FILE_NAME = "cp932.bin"
    const val TABLE_BYTES = 131_072 // 65,536 entries * 2 bytes (UTF-16LE)

    private val charset: Charset by lazy {
        runCatching { Charset.forName("MS932") }
            .recoverCatching { Charset.forName("Shift_JIS") }
            .getOrDefault(Charsets.US_ASCII)
    }

    /** Computes the 131,072-byte CP932 -> UTF-16LE lookup table in memory. */
    fun generateBytes(): ByteArray {
        val table = ByteArray(TABLE_BYTES)
        val oneByte = ByteArray(1)
        val twoBytes = ByteArray(2)

        for (code in 0..0xFF) {
            if ((code in 0x81..0x9F) || (code in 0xE0..0xFC)) continue
            oneByte[0] = code.toByte()
            val decoded = String(oneByte, charset)
            val ch = if (decoded.length == 1 && decoded[0] != '\uFFFD') decoded[0].code else 0
            table[code * 2] = (ch and 0xFF).toByte()
            table[code * 2 + 1] = ((ch ushr 8) and 0xFF).toByte()
        }

        for (lead in 0x81..0xFC) {
            if (lead in 0xA0..0xDF) continue
            twoBytes[0] = lead.toByte()
            for (trail in 0x40..0xFC) {
                if (trail == 0x7F) continue
                twoBytes[1] = trail.toByte()
                val decoded = String(twoBytes, charset)
                if (decoded.length == 1 && decoded[0] != '\uFFFD') {
                    val code = (lead shl 8) or trail
                    val ch = decoded[0].code
                    table[code * 2] = (ch and 0xFF).toByte()
                    table[code * 2 + 1] = ((ch ushr 8) and 0xFF).toByte()
                }
            }
        }
        return table
    }

    /** Ensures `<gameDir>/cp932.bin` exists with the expected 131,072-byte size. */
    fun ensureGenerated(gameDir: File): Boolean {
        if (!gameDir.isDirectory) return false
        val target = File(gameDir, FILE_NAME)
        if (target.isFile && target.length() == TABLE_BYTES.toLong()) return true
        val temp = File(gameDir, ".incoming-$FILE_NAME")
        return try {
            temp.writeBytes(generateBytes())
            if (target.exists() && !target.delete()) {
                temp.delete()
                return false
            }
            if (!temp.renameTo(target)) {
                temp.delete()
                return false
            }
            true
        } catch (_: Exception) {
            temp.delete()
            false
        }
    }
}
