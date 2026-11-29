package org.touhou.android

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class Th06ImportRulesTest {
    @Test fun recognizesBothSourceDocumentedArchiveNamingSets() {
        val japanese = listOf(
            "紅魔郷CM.dat", "紅魔郷ED.DAT", "紅魔郷IN.dat", "紅魔郷MD.dat", "紅魔郷ST.dat", "紅魔郷TL.dat"
        )
        val english = listOf(
            "KOUMAKYO_CM.dat", "KOUMAKYO_ED.dat", "KOUMAKYO_IN.dat", "KOUMAKYO_MD.dat", "KOUMAKYO_ST.dat", "KOUMAKYO_TL.dat"
        )
        assertEquals(japanese, Th06ImportRules.requiredArchiveSet(japanese))
        assertEquals(english, Th06ImportRules.requiredArchiveSet(english))
        assertFalse(Th06ImportRules.requiredArchiveSet(listOf("CM.dat", "ED.DAT", "IN.dat", "MD.dat", "ST.dat")) != null)
        assertFalse(Th06ImportRules.requiredArchiveSet(japanese.dropLast(1) + "TOLOL_TL.dat") != null)
        assertFalse(Th06ImportRules.requiredArchiveSet(japanese.map { if (it == "紅魔郷ED.DAT") "紅魔郷ED.dat" else it }) != null)
    }

    @Test fun rejectsPathTraversalAndSeparators() {
        for (unsafe in listOf("..", "../outside", "a/b", "a\\b", "C:escape")) {
            try {
                Th06ImportRules.safeName(unsafe)
                throw AssertionError("accepted unsafe name: $unsafe")
            } catch (_: java.io.IOException) { }
        }
        assertEquals("data", Th06ImportRules.safeName("data"))
    }
}
