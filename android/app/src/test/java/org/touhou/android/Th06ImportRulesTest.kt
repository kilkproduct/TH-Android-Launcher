package org.touhou.android

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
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
        // A role is identified by its suffix, matching the reference engine.
        // Bare "CM.dat" (no prefix) is still a valid CM archive; the set is
        // rejected here because the ED/IN/MD/ST roles are incomplete.
        assertNull(Th06ImportRules.requiredArchiveSet(listOf("CM.dat", "ED.DAT", "IN.dat", "MD.dat", "ST.dat")))
        assertNull(Th06ImportRules.requiredArchiveSet(japanese.dropLast(1)))
        // Case and prefix vary between releases; both spellings of ED are accepted.
        assertNotNull(
            Th06ImportRules.requiredArchiveSet(
                japanese.map { if (it == "紅魔郷ED.DAT") "紅魔郷ED.dat" else it }
            )
        )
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
