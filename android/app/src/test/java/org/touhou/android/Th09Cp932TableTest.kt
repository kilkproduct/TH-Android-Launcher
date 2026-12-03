package org.touhou.android

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class Th09Cp932TableTest {

    @get:Rule
    val tempDir = TemporaryFolder()

    private fun lookup(table: ByteArray, sjisCode: Int): Int {
        val lo = table[sjisCode * 2].toInt() and 0xFF
        val hi = table[sjisCode * 2 + 1].toInt() and 0xFF
        return lo or (hi shl 8)
    }

    @Test
    fun `generates exact 131072 byte table with ASCII and Japanese Shift-JIS mappings`() {
        val table = Th09Cp932Table.generateBytes()
        assertEquals(Th09Cp932Table.TABLE_BYTES, table.size)

        // ASCII identity.
        assertEquals('A'.code, lookup(table, 0x41))
        assertEquals('9'.code, lookup(table, 0x39))

        // Japanese Hiragana 'あ' (Shift-JIS 0x82A0 -> U+3042) and Kanji '花' (Shift-JIS 0x89D4 -> U+82B1).
        assertEquals(0x3042, lookup(table, 0x82A0))
        assertEquals(0x82B1, lookup(table, 0x89D4))
    }

    @Test
    fun `writes and caches cp932 bin atomically inside game directory`() {
        val dir = tempDir.newFolder("games-th09")
        assertTrue(Th09Cp932Table.ensureGenerated(dir))
        val target = File(dir, Th09Cp932Table.FILE_NAME)
        assertTrue(target.isFile)
        assertEquals(Th09Cp932Table.TABLE_BYTES.toLong(), target.length())
        // Second call is idempotent.
        assertTrue(Th09Cp932Table.ensureGenerated(dir))
    }
}
