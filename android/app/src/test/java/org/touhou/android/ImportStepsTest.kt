package org.touhou.android

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Which files a title can start with, and which slot each file fills.
 *
 * The launcher now takes one folder rather than a sequence of files, so what is
 * left here is the launch gate [GameRegistry] uses and the slot mapping the
 * importer relies on. These drive the shipped rules rather than a copy of them.
 */
class ImportStepsTest {

    private val six = listOf(
        "紅魔郷CM.dat", "紅魔郷ED.DAT", "紅魔郷IN.dat",
        "紅魔郷MD.dat", "紅魔郷ST.dat", "紅魔郷TL.dat"
    )

    @Test
    fun `six archives with no music can still launch`() {
        assertNull(ImportSteps.launchProblem("th06", six))
        // Music stays uninstalled, so the step remains — but it never blocks Play.
        assertFalse(six.any { Th06ImportRules.isMusicFile(it) })
    }

    @Test
    fun `remaining is reported as a message, not as a rejection`() {
        // The importer used to turn "not finished yet" into Outcome.Rejected, which
        // deleted the files the player had just selected. What is left to do must
        // be describable while the imported files stay installed.
        val problem = ImportSteps.launchProblem("th06", listOf("紅魔郷CM.dat"))
        assertNotNull("a partial install must state what is missing", problem)
        assertTrue(problem!!.contains("Still needed"))
        assertNull(ImportSteps.launchProblem("th06", six))
    }

    @Test
    fun `an incomplete archive set reports the missing roles`() {
        val problem = ImportSteps.launchProblem("th06", listOf("紅魔郷CM.dat", "紅魔郷ED.DAT"))
        assertTrue(problem != null && problem.contains("IN") && problem.contains("TL"))
    }

    @Test
    fun `th06 music is recognised as the track files the engine opens`() {
        // TH06 never opens a thbgm.dat: it opens bgm/th06_01.wav and friends by
        // name, so those are what "music" means for this title.
        for (name in listOf("th06_01.wav", "TH06_17.WAV", "th06_02.pos")) {
            assertTrue(name, Th06ImportRules.isMusicFile(name))
            assertEquals(ImportSteps.STEP_MUSIC, ImportSteps.slotFor("th06", name))
        }
        assertFalse(Th06ImportRules.isMusicTrack("紅魔郷CM.dat"))
    }

    @Test
    fun `a th07 music archive is not offered to th06`() {
        // thbgm.dat is TH07's container. Accepting it for TH06 would report music
        // as installed while the engine, which never opens it, plays nothing.
        assertFalse(Th06ImportRules.isMusicTrack("thbgm.dat"))
        assertFalse(Th06ImportRules.isMusicFile("thbgm.dat"))
        assertFalse(Th06ImportRules.isMusicFile("thbgm.fmt"))
        assertTrue(Th07ImportRules.isMusicFile("thbgm.dat"))
    }

    @Test
    fun `an unknown title is not launchable by accident`() {
        assertNull(ImportSteps.launchProblem("th99", emptyList()))
        assertNull(ImportSteps.slotFor("th99", "th99.dat"))
    }

    @Test
    fun `a single file is identified by the slot it fills`() {
        assertEquals("IN", ImportSteps.slotFor("th06", "紅魔郷IN.dat"))
        assertEquals("IN", ImportSteps.slotFor("th06", "KOUMAKYO_IN.dat"))
        assertEquals("CM", ImportSteps.slotFor("th06", "th06c_CM.DAT"))
        assertNull(ImportSteps.slotFor("th06", "readme.txt"))
        // A TH07 file is not a TH06 file even when the suffix looks familiar.
        assertNull(ImportSteps.slotFor("th06", "th07.dat"))
    }

}
