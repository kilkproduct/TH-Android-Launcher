package org.touhou.android

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The folder import has to accept the folders real installs actually have and
 * refuse the ones that cannot work, with a reason that says what to do. Both
 * halves are pinned here.
 */
class FolderImportTest {

    private val th06Folder = listOf(
        "紅魔郷CM.DAT", "紅魔郷ED.DAT", "紅魔郷IN.DAT",
        "紅魔郷MD.DAT", "紅魔郷ST.DAT", "紅魔郷TL.DAT",
        "thbgm.dat", "readme.txt", "custom.exe"
    )

    private fun ready(result: FolderImport.Result): FolderImport.Result.Ready {
        assertTrue("expected the folder to be accepted, got $result", result is FolderImport.Result.Ready)
        return result as FolderImport.Result.Ready
    }

    private fun rejection(result: FolderImport.Result): String {
        assertTrue("expected the folder to be refused, got $result", result is FolderImport.Result.Rejection)
        return (result as FolderImport.Result.Rejection).reason
    }

    @Test
    fun `a complete th06 folder needs one pick and copies six archives plus music`() {
        val plan = ready(FolderImport.plan("th06", th06Folder)).plan
        val roles = plan.map { it.role }
        assertEquals(listOf("CM", "ED", "IN", "MD", "ST", "TL", "music"), roles)
        assertEquals(6, plan.count { it.required })
        // Nothing else in the folder is copied: the engine never opens a readme.
        assertEquals(7, plan.size)
        assertTrue(plan.none { it.sourceName == "readme.txt" || it.sourceName == "custom.exe" })
    }

    @Test
    fun `music is copied when present and never required`() {
        val withoutMusic = th06Folder - "thbgm.dat"
        val plan = ready(FolderImport.plan("th06", withoutMusic)).plan
        assertEquals(6, plan.size)
        assertFalse(plan.any { it.role == ImportSteps.STEP_MUSIC })
    }

    @Test
    fun `a folder with a missing archive is refused and names it`() {
        val reason = rejection(FolderImport.plan("th06", th06Folder - "紅魔郷TL.DAT"))
        assertTrue(reason, reason.contains("TL"))
        assertTrue(reason, reason.contains("folder"))
    }

    @Test
    fun `the english and prefixed spellings are accepted the same way`() {
        val english = listOf(
            "KOUMAKYO_CM.dat", "KOUMAKYO_ED.dat", "KOUMAKYO_IN.dat",
            "KOUMAKYO_MD.dat", "KOUMAKYO_ST.dat", "KOUMAKYO_TL.dat", "THBGM.DAT"
        )
        val plan = ready(FolderImport.plan("th06", english)).plan
        assertEquals(7, plan.size)
        // Files keep their own spelling so the archive the engine opens matches
        // what is on disk.
        assertTrue(plan.contains(FolderImport.Plan("TL", "KOUMAKYO_TL.dat", "KOUMAKYO_TL.dat")))
    }

    @Test
    fun `a folder of files that are not archives is refused rather than installed`() {
        val plan = ready(FolderImport.plan("th06", th06Folder)).plan
        val reason = FolderImport.unreadableReason(plan, th06Folder.toSet())
        assertNotNull("every archive being unreadable must be refused", reason)
        assertTrue(reason!!.contains("CM"))
        assertTrue(reason.lowercase().contains("complete"))
    }

    @Test
    fun `one damaged archive does not block a folder that can still be imported`() {
        // Refusing the whole folder over one bad file would make an otherwise
        // playable install unimportable.
        val plan = ready(FolderImport.plan("th06", th06Folder)).plan
        assertNull(FolderImport.unreadableReason(plan, setOf("紅魔郷ED.DAT")))
    }

    @Test
    fun `music is never counted when deciding whether the archives are readable`() {
        // thbgm.dat is not a PBG3 archive, so it can never be "unreadable" in that
        // sense; counting it would refuse a good folder that happens to have music.
        val plan = ready(FolderImport.plan("th06", th06Folder)).plan
        assertNull(FolderImport.unreadableReason(plan, setOf("thbgm.dat")))
        assertNull(FolderImport.unreadableReason(plan, emptySet()))
    }

    @Test
    fun `music is taken from the BGM subfolder when it is there`() {
        // Real installs put the music in BGM/ next to the archives, and the
        // engine plays bgm/th06.wav by that route. Refusing that layout would
        // refuse a correct install.
        val candidates = th06Folder.map { FolderImport.Candidate(it, ".") } +
            listOf(
                FolderImport.Candidate("thbgm.dat", "BGM"),
                FolderImport.Candidate("th06.wav", "BGM")
            )
        val plan = ready(FolderImport.plan("th06", candidates)).plan
        val music = plan.single { it.role == ImportSteps.STEP_MUSIC }
        assertEquals("thbgm.dat", music.sourceName)
        assertEquals("BGM", music.directory)
        assertFalse(music.required)
    }

    @Test
    fun `a top-level archive wins over one in the music folder`() {
        // Both are the file the engine opens by name, so the result must not
        // depend on which folder the picker happened to list first.
        val candidates = listOf(
            FolderImport.Candidate("thbgm.dat", "BGM"),
            FolderImport.Candidate("thbgm.dat", ".")
        ) + th06Folder.map { FolderImport.Candidate(it) }
        val music = ready(FolderImport.plan("th06", candidates)).plan
            .single { it.role == ImportSteps.STEP_MUSIC }
        assertEquals(".", music.directory)
    }

    @Test
    fun `archives in the music folder are not mistaken for the game`() {
        // A stray archive copy inside BGM must not fill a role: the engine loads
        // these from the game directory, and one picked up from a subfolder would
        // make the import succeed while the launch failed.
        val names = th06Folder - "紅魔郷TL.DAT"
        val candidates = names.map { FolderImport.Candidate(it) } +
            listOf(FolderImport.Candidate("紅魔郷TL.DAT", "BGM"))
        assertTrue(FolderImport.plan("th06", candidates) is FolderImport.Result.Rejection)
    }

    @Test
    fun `a th06 font in the folder is taken but never required`() {
        // TH06 draws its text with MS Gothic, but Windows keeps it in the system
        // font folder, so requiring it here would refuse most real installs.
        val withoutFont = ready(FolderImport.plan("th06", th06Folder)).plan
        assertFalse(withoutFont.any { it.role == ImportSteps.STEP_FONT })

        val withFont = ready(FolderImport.plan("th06", th06Folder + "MSGothic.ttc")).plan
        val font = withFont.single { it.role == ImportSteps.STEP_FONT }
        assertFalse("the font must not gate the import", font.required)
        assertEquals("MSGothic.ttc", font.sourceName)
    }

    @Test
    fun `a saved score file is carried over but never required`() {
        val plan = ready(FolderImport.plan("th06", th06Folder + "score.dat")).plan
        val score = plan.single { it.sourceName == "score.dat" }
        assertFalse(score.required)
        // Absent is the normal first run, so it must not change the plan otherwise.
        assertEquals(7, ready(FolderImport.plan("th06", th06Folder)).plan.size)
    }

    @Test
    fun `th07 needs its archive and font but not its music`() {
        val plan = ready(FolderImport.plan("th07", listOf("th07.dat", "msgothic.ttc"))).plan
        assertEquals(listOf("game", "font"), plan.map { it.role })
        assertFalse(plan.any { it.role == ImportSteps.STEP_MUSIC })
    }

    @Test
    fun `th07 music is picked up when it is there`() {
        val plan = ready(FolderImport.plan("th07", listOf("th07.dat", "msgothic.ttc", "thbgm.dat"))).plan
        assertEquals(listOf("game", "font", "music"), plan.map { it.role })
    }

    @Test
    fun `a th07 folder without the font says which file to add`() {
        val reason = rejection(FolderImport.plan("th07", listOf("th07.dat")))
        assertTrue(reason, reason.contains("msgothic.ttc"))
        assertTrue(reason, reason.contains("fonts folder"))
    }

    @Test
    fun `a th07 folder without the game archive names th07 dat`() {
        val reason = rejection(FolderImport.plan("th07", listOf("msgothic.ttc", "thbgm.dat")))
        assertTrue(reason, reason.contains("th07.dat"))
    }

    @Test
    fun `an empty or unreadable folder is refused`() {
        assertTrue(rejection(FolderImport.plan("th06", emptyList())).contains("folder"))
        assertTrue(rejection(FolderImport.plan("th07", emptyList())).contains("folder"))
    }

    @Test
    fun `an unknown title is inert`() {
        assertTrue(FolderImport.plan("th08", listOf("th08.dat")) is FolderImport.Result.Rejection)
    }
}
