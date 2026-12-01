package org.touhou.android

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

/**
 * TH06 install-name resolution must match what the engine can actually find.
 *
 * TH06 is a Windows game that stores its archives with varying prefixes and
 * casing ("紅魔郷CM.dat", "th06e_CM.DAT", "KOUMAKYO_CM.dat", …). Requiring one
 * exact spelling per role rejected real installs. The contract is now:
 * resolve each role by its documented suffix (case-insensitively), accept the
 * Japanese and English canonical sets, and reject only genuine ambiguity.
 */
class Th06InstallValidationTest {

    private fun tempDir(): File = Files.createTempDirectory("th06-names-test").toFile()

    @Test fun acceptsTheDocumentedJapaneseSet() {
        val names = listOf("紅魔郷CM.dat", "紅魔郷ED.DAT", "紅魔郷IN.dat", "紅魔郷MD.dat", "紅魔郷ST.dat", "紅魔郷TL.dat")
        assertEquals(names, Th06ImportRules.requiredArchiveSet(names))
    }

    @Test fun acceptsTheDocumentedEnglishSet() {
        val names = listOf("KOUMAKYO_CM.dat", "KOUMAKYO_ED.dat", "KOUMAKYO_IN.dat", "KOUMAKYO_MD.dat", "KOUMAKYO_ST.dat", "KOUMAKYO_TL.dat")
        assertEquals(names, Th06ImportRules.requiredArchiveSet(names))
    }

    @Test fun acceptsPrefixedAndMixedCaseVariantArchives() {
        // A real 1.02 install ships names like these; the engine finds them by suffix.
        val names = listOf("th06e_CM.DAT", "th06e_ED.DAT", "th06e_IN.DAT", "th06e_MD.DAT", "th06e_ST.DAT", "th06e_TL.DAT")
        val resolved = Th06ImportRules.requiredArchiveSet(names)
        assertEquals(names, resolved)
    }

    @Test fun resolvesEachFileForTheEngineArgumentList() {
        val names = listOf("th06e_CM.DAT", "th06e_ED.DAT", "th06e_IN.DAT", "th06e_MD.DAT", "th06e_ST.DAT", "th06e_TL.DAT")
        val required = Th06ImportRules.requiredArchiveSet(names)!!
        assertEquals("th06e_ST.DAT", Th06ImportRules.matchingArchiveName(names, required[4]))
    }

    @Test fun rejectsAnIncompleteSet() {
        val names = listOf("紅魔郷CM.dat", "紅魔郷ED.DAT", "紅魔郷IN.dat", "紅魔郷MD.dat", "紅魔郷ST.dat")
        assertEquals(null, Th06ImportRules.requiredArchiveSet(names))
    }

    @Test fun rejectsAmbiguousDuplicatesForTheSameRole() {
        val names = listOf(
            "紅魔郷CM.dat", "KOUMAKYO_CM.dat",
            "紅魔郷ED.DAT", "紅魔郷IN.dat", "紅魔郷MD.dat", "紅魔郷ST.dat", "紅魔郷TL.dat"
        )
        assertEquals(null, Th06ImportRules.requiredArchiveSet(names))
    }

    @Test fun ignoresUnrelatedFilesInTheFolder() {
        val names = listOf(
            "紅魔郷CM.dat", "紅魔郷ED.DAT", "紅魔郷IN.dat", "紅魔郷MD.dat", "紅魔郷ST.dat", "紅魔郷TL.dat",
            "readme.txt", "custom.exe", "cfg.dat"
        )
        assertEquals(
            listOf("紅魔郷CM.dat", "紅魔郷ED.DAT", "紅魔郷IN.dat", "紅魔郷MD.dat", "紅魔郷ST.dat", "紅魔郷TL.dat"),
            Th06ImportRules.requiredArchiveSet(names)
        )
    }

    @Test fun editableScriptArchivesAreAcceptedSoUsersCanRunThem() {
        // Submitting a folder that contains unpacked .ecl/.anm scripts (as the
        // original game permits) must not break install-name detection.
        val names = listOf(
            "紅魔郷CM.dat", "紅魔郷ED.DAT", "紅魔郷IN.dat", "紅魔郷MD.dat", "紅魔郷ST.dat", "紅魔郷TL.dat",
            "stage01.ecl", "enemy.anm"
        )
        assertTrue(Th06ImportRules.requiredArchiveSet(names) != null)
    }
}
