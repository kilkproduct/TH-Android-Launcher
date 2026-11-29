package org.touhou.android

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

class Th07ImportRulesTest {
    @Test fun resolvesRequiredFilesCaseInsensitivelyButRejectsAmbiguousDuplicates() {
        assertEquals("TH07.DAT", Th07ImportRules.matchingName(listOf("readme.txt", "TH07.DAT"), "th07.dat"))
        assertEquals(null, Th07ImportRules.matchingName(listOf("th07.dat", "TH07.DAT"), "th07.dat"))
        assertEquals(null, Th07ImportRules.matchingName(listOf("notes.txt"), "th07.dat"))
    }

    @Test fun verifiesTheEngineDocumentedBgmArchiveHeader() {
        val header = ByteBuffer.allocate(16).order(ByteOrder.LITTLE_ENDIAN)
            .putInt(0x5641575a).putInt(1).putInt(0x700).putInt(0).array()
        assertTrue(Th07ImportRules.hasBgmHeader(header))
        header[4] = 2
        assertFalse(Th07ImportRules.hasBgmHeader(header))
        assertFalse(Th07ImportRules.hasBgmHeader(byteArrayOf(0x5a, 0x57, 0x41)))
    }

    @Test fun recognizesSupportedTrueTypeAndOpenTypeHeadersOnly() {
        assertTrue(Th07ImportRules.hasFontMagic(byteArrayOf(0, 1, 0, 0)))
        assertTrue(Th07ImportRules.hasFontMagic("ttcf".toByteArray(Charsets.US_ASCII)))
        assertTrue(Th07ImportRules.hasFontMagic("OTTO".toByteArray(Charsets.US_ASCII)))
        assertFalse(Th07ImportRules.hasFontMagic("DATA".toByteArray(Charsets.US_ASCII)))
        assertFalse(Th07ImportRules.hasFontMagic(byteArrayOf(0, 1, 0)))
    }
}
