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
        "th06_01.wav", "th06_01.pos", "readme.txt", "custom.exe"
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
        // Both the track and its loop points count as music: without the .pos the
        // track cannot loop, so they travel together.
        assertEquals(listOf("CM", "ED", "IN", "MD", "ST", "TL", "music", "music"), roles)
        assertEquals(6, plan.count { it.required })
        // Nothing else in the folder is copied: the engine never opens a readme.
        assertEquals(8, plan.size)
        assertTrue(plan.none { it.sourceName == "readme.txt" || it.sourceName == "custom.exe" })
    }

    @Test
    fun `music is copied when present and never required`() {
        val withoutMusic = th06Folder - "th06_01.wav" - "th06_01.pos"
        val plan = ready(FolderImport.plan("th06", withoutMusic)).plan
        assertEquals(6, plan.size)
        assertFalse(plan.any { it.role == ImportSteps.STEP_MUSIC })
        // Absent music must never refuse the folder, and must never be required.
        assertEquals(6, plan.count { it.required })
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
            "KOUMAKYO_MD.dat", "KOUMAKYO_ST.dat", "KOUMAKYO_TL.dat", "TH06_01.WAV"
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
        // A music track is not a PBG3 archive, so it can never be "unreadable" in
        // that sense; counting it would refuse a good folder that has music.
        val plan = ready(FolderImport.plan("th06", th06Folder)).plan
        assertNull(FolderImport.unreadableReason(plan, setOf("th06_01.wav")))
        assertNull(FolderImport.unreadableReason(plan, emptySet()))
    }

    @Test
    fun `every track in the BGM subfolder is copied, flattened into the game folder`() {
        // This is the layout a Windows install has: the archives at the top level
        // and the music in BGM/. The engine opens bgm/th06_01.wav by name, so the
        // track has to leave the subfolder behind on the way in.
        val archiveOnly = th06Folder - "th06_01.wav" - "th06_01.pos"
        val candidates = archiveOnly.map { FolderImport.Candidate(it, ".") } + listOf(
            FolderImport.Candidate("th06_01.wav", "BGM"),
            FolderImport.Candidate("th06_01.pos", "BGM"),
            FolderImport.Candidate("th06_02.wav", "BGM"),
            FolderImport.Candidate("th06_02.pos", "BGM")
        )
        val music = ready(FolderImport.planForFolder("th06", candidates)).plan
            .filter { it.role == ImportSteps.STEP_MUSIC }
        assertEquals(4, music.size)
        assertTrue(music.all { it.directory == "BGM" })
        // Flattened: same name in, same name out, no BGM/ prefix.
        assertTrue(music.all { it.sourceName == it.targetName && !it.targetName.contains("/") })
        assertFalse(music.any { it.required })
    }

    @Test
    fun `a top-level track wins over a copy in the music folder`() {
        // The result must not depend on which folder the picker listed first.
        val candidates = th06Folder.map { FolderImport.Candidate(it, ".") } +
            listOf(FolderImport.Candidate("th06_01.wav", "BGM"))
        val music = ready(FolderImport.planForFolder("th06", candidates)).plan
            .single { it.sourceName == "th06_01.wav" }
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
        assertTrue(FolderImport.planForFolder("th06", candidates) is FolderImport.Result.Rejection)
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
        // th06Folder now carries a track and its loop points, hence 8 entries.
        assertEquals(8, ready(FolderImport.plan("th06", th06Folder)).plan.size)
    }

    @Test
    fun `th07 takes its archive and an offered font but not its music`() {
        val plan = ready(FolderImport.plan("th07", listOf("th07.dat", "msgothic.ttc"))).plan
        assertEquals(listOf("game", "font"), plan.map { it.role })
        assertFalse(plan.any { it.role == ImportSteps.STEP_MUSIC })
    }

    @Test
    fun `th07 music is picked up from bgm, archive and table together`() {
        // The engine reads bgm/thbgm.fmt at startup and streams the archive, so a
        // usable install has both. The table lives in bgm/, which is why the
        // importer reads that folder for TH07 too.
        val candidates = listOf(
            FolderImport.Candidate("th07.dat"),
            FolderImport.Candidate("msgothic.ttc"),
            FolderImport.Candidate("thbgm.dat"),
            FolderImport.Candidate("thbgm.fmt", "bgm")
        )
        val plan = ready(FolderImport.planForFolder("th07", candidates)).plan
        assertEquals(listOf("game", "font", "music", "music"), plan.map { it.role })
        assertEquals("bgm", plan.single { it.sourceName == "thbgm.fmt" }.directory)
    }

    @Test
    fun `th07 music without its table is not installed and the game still starts`() {
        // The table is what turns the archive into playable tracks, so an archive with
        // no table is not music. It used to be refused outright, on the grounds that
        // the engine could not start without bgm/thbgm.fmt -- true until the engine was
        // patched to run without music, and wrong now. Refusing the folder would block
        // a game that plays perfectly well.
        val plan = ready(
            FolderImport.plan("th07", listOf("th07.dat", "msgothic.ttc", "thbgm.dat"))
        ).plan
        assertEquals(listOf("game", "font"), plan.map { it.role })
        assertTrue(
            "an archive with no table must not be installed as music",
            plan.none { it.sourceName == "thbgm.dat" }
        )
    }

    @Test
    fun `th07 runs without any music at all`() {
        val plan = ready(FolderImport.plan("th07", listOf("th07.dat", "msgothic.ttc"))).plan
        assertEquals(listOf("game", "font"), plan.map { it.role })
    }

    @Test
    fun `a th07 folder without the font still imports`() {
        // It used to be refused, which made a folder that plays perfectly
        // unusable: the app ships a font and writes it before the engine starts,
        // so the player need not have MS Gothic at all.
        val plan = ready(FolderImport.plan("th07", listOf("th07.dat"))).plan
        assertEquals(listOf("game"), plan.map { it.role })
    }

    @Test
    fun `a th07 font in the folder is still taken and preferred`() {
        // It is the original face, so when it is there the app uses it rather than
        // its own.
        val plan = ready(FolderImport.plan("th07", listOf("th07.dat", "msgothic.ttc"))).plan
        assertEquals(listOf("game", "font"), plan.map { it.role })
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
        assertTrue(FolderImport.plan("th99", listOf("th99.dat")) is FolderImport.Result.Rejection)
    }
}
