package org.touhou.android

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The engine opens `msgothic.ttc` by that exact name, so a wrong file stored
 * under it is worse than a missing one: the launch then reports a font error
 * pointing at a file that looks correct. These pin what is accepted.
 */
class FontInstallRulesTest {

    private fun header(vararg bytes: Int) = ByteArray(bytes.size) { bytes[it].toByte() }

    @Test
    fun `a truetype collection is accepted`() {
        // 'ttcf' — the header of the .ttc Windows ships.
        assertTrue(FontInstallRules.looksLikeFont(header(0x74, 0x74, 0x63, 0x66)))
    }

    @Test
    fun `a single face font is accepted`() {
        // 0x00010000, and the CFF flavour SDL_ttf also opens.
        assertTrue(FontInstallRules.looksLikeFont(header(0x00, 0x01, 0x00, 0x00)))
        assertTrue(FontInstallRules.looksLikeFont(header(0x4F, 0x54, 0x54, 0x4F)))
    }

    @Test
    fun `a zip or a text file is refused`() {
        // 'PK..' and plain text: the common things a renamed download turns out to be.
        assertFalse(FontInstallRules.looksLikeFont(header(0x50, 0x4B, 0x03, 0x04)))
        assertFalse(FontInstallRules.looksLikeFont("hello".toByteArray()))
    }

    @Test
    fun `an empty or truncated file is refused`() {
        assertFalse(FontInstallRules.looksLikeFont(ByteArray(0)))
        assertFalse(FontInstallRules.looksLikeFont(header(0x74, 0x74)))
    }

    @Test
    fun `the file is stored under the name the engine opens`() {
        val ttc = header(0x74, 0x74, 0x63, 0x66)
        // Whatever the picker reported, the engine's name is what matters.
        assertEquals("msgothic.ttc", FontInstallRules.storedName("MSGOTHIC.TTC", ttc))
        assertEquals("msgothic.ttc", FontInstallRules.storedName("msgothic (1).ttc", ttc))
        assertEquals("msgothic.ttc", FontInstallRules.storedName("NotoSansJP-Regular.ttf", ttc))
    }

    @Test
    fun `a file that is not a font is rejected whatever it is called`() {
        val zip = header(0x50, 0x4B, 0x03, 0x04)
        assertNull(FontInstallRules.storedName("msgothic.ttc", zip))
        assertNull(FontInstallRules.storedName("", header(0x74, 0x74, 0x63, 0x66)))
    }

    @Test
    fun `th06 counts as having a font under its own fallback name`() {
        // The bug this covers: the bundled font is given to TH06 under the name the
        // engine falls back to, so checking only msgothic.ttc reported it missing
        // and kept offering an install the player did not need.
        assertEquals(listOf("msgothic.ttc", "NotoSansJP-Regular.ttf"), FontInstallRules.namesFor("th06"))
    }

    @Test
    fun `th07 has no fallback and only ever opens msgothic`() {
        assertEquals(listOf("msgothic.ttc"), FontInstallRules.namesFor("th07"))
    }
}
