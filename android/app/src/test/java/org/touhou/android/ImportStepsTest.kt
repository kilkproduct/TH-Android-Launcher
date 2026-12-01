package org.touhou.android

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The sequence the player experiences: pick the game, then it asks for music.
 * These drive [ImportSteps] directly, so they test the shipped rules rather than
 * a copy of them.
 */
class ImportStepsTest {

    private val six = listOf(
        "紅魔郷CM.dat", "紅魔郷ED.DAT", "紅魔郷IN.dat",
        "紅魔郷MD.dat", "紅魔郷ST.dat", "紅魔郷TL.dat"
    )

    private fun keys(gameId: String, installed: List<String>) =
        ImportSteps.pending(gameId, installed).map { it.key }

    @Test
    fun `th06 asks for archives first, then music`() {
        assertEquals(listOf("archives", "music"), keys("th06", emptyList()))
    }

    @Test
    fun `archives arrive and only music is asked for next`() {
        assertEquals(listOf("music"), keys("th06", six))
    }

    @Test
    fun `a complete install asks for nothing`() {
        assertTrue(keys("th06", six + "thbgm.dat").isEmpty())
    }

    @Test
    fun `a partial selection is a normal intermediate state`() {
        // The old importer rejected this outright; it must simply ask again.
        assertEquals(listOf("archives", "music"), keys("th06", listOf("紅魔郷CM.dat")))
    }

    @Test
    fun `six archives with no music can still launch`() {
        assertNull(ImportSteps.launchProblem("th06", six))
        // Music stays uninstalled, so the step remains — but it never blocks Play.
        assertFalse(six.any { Th06ImportRules.isMusicArchive(it) })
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
    fun `thbgm dat is recognised under the spellings installs use`() {
        for (name in listOf("thbgm.dat", "THBGM.DAT", "Thbgm.Dat")) {
            assertTrue(name, Th06ImportRules.isMusicArchive(name))
            assertEquals(ImportSteps.STEP_MUSIC, ImportSteps.slotFor("th06", name))
        }
        assertFalse(Th06ImportRules.isMusicArchive("紅魔郷CM.dat"))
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

    @Test
    fun `th07 asks for the game, then the font, then the music`() {
        assertEquals(listOf("archives"), keys("th07", emptyList()))
        assertEquals(listOf("font"), keys("th07", listOf("th07.dat", "red_01.anm")))
        assertEquals(listOf("music"), keys("th07", listOf("th07.dat", "msgothic.ttc")))
        assertTrue(keys("th07", listOf("th07.dat", "msgothic.ttc", "thbgm.dat")).isEmpty())
    }

    @Test
    fun `th07 font and music are not asked for twice under different casing`() {
        assertTrue(keys("th07", listOf("TH07.DAT", "MSGothic.ttc", "ThBgm.dat")).isEmpty())
    }

    @Test
    fun `an unknown title asks for nothing rather than guessing`() {
        assertTrue(keys("th99", emptyList()).isEmpty())
    }
}
