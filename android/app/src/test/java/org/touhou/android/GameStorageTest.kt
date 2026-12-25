package org.touhou.android

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * GameStorage root layout and legacy migration, exercised against real
 * temp directories. The contract: saves live under `<media>/saves/<id>`,
 * language packs under `<media>/languages/<id>`, migration copies legacy
 * internal files without overwriting newer destinations and without ever
 * deleting the legacy copies it copied from.
 */
class GameStorageTest {
    @get:Rule
    val temporary = TemporaryFolder()

    private fun roots(): Pair<GameStorage.Roots, File> {
        val internal = temporary.newFolder("internal")
        val shared = temporary.newFolder("media")
        return GameStorage.Roots(internal, shared, GameStorage.RootKind.ANDROID_MEDIA) to internal
    }

    private fun write(file: File, text: String) {
        file.parentFile?.mkdirs()
        file.writeText(text)
    }

    @Test
    fun `saves and languages dirs sit under the shared roots and are created on demand`() {
        val (roots, _) = roots()

        val saves = GameStorage.savesDir(roots, "th10")
        val languages = GameStorage.languagesDir(roots, "th10")

        assertEquals(File(roots.sharedRoot, "saves/th10"), saves)
        assertEquals(File(roots.sharedRoot, "languages/th10"), languages)
        assertTrue(saves.isDirectory)
        assertTrue(languages.isDirectory)
    }

    @Test
    fun `migration copies legacy saves and overlay into the media layout`() {
        val (roots, internal) = roots()
        write(File(internal, "saves/th06/score.dat"), "scores")
        write(File(internal, "saves/th06/replay/th06rep1.rpy"), "replay")
        write(File(internal, "games/th06/thpatch/title02.png"), "png-bytes")
        write(File(internal, "games/th06/thpatch/.installed"), "patch=lang_en\n")

        val result = GameStorage.migrateGame(roots, "th06")

        assertTrue(result.errors.isEmpty())
        // Two saves + the overlay image + its .installed marker.
        assertEquals(4, result.copiedFiles)
        assertEquals("scores", File(roots.sharedRoot, "saves/th06/score.dat").readText())
        assertEquals("replay", File(roots.sharedRoot, "saves/th06/replay/th06rep1.rpy").readText())
        assertEquals("png-bytes", File(roots.sharedRoot, "languages/th06/title02.png").readText())
        assertTrue(File(roots.sharedRoot, "languages/th06/.installed").isFile)
        // The legacy copies stay put: migration never deletes its sources.
        assertTrue(File(internal, "saves/th06/score.dat").isFile)
        assertTrue(File(internal, "games/th06/thpatch/title02.png").isFile)
    }

    @Test
    fun `migration is idempotent and never overwrites an existing destination`() {
        val (roots, internal) = roots()
        write(File(internal, "saves/th10/score.dat"), "legacy")
        write(File(roots.sharedRoot, "saves/th10/score.dat"), "current")

        val first = GameStorage.migrateGame(roots, "th10")
        assertEquals(0, first.copiedFiles)
        assertEquals(1, first.skippedExisting)
        assertEquals("current", File(roots.sharedRoot, "saves/th10/score.dat").readText())

        val second = GameStorage.migrateGame(roots, "th10")
        assertEquals(0, second.copiedFiles)
        assertTrue(second.errors.isEmpty())
    }

    @Test
    fun `with no media root saves stay internal but languages still move`() {
        val internal = temporary.newFolder("internal")
        val roots = GameStorage.Roots(internal, internal, GameStorage.RootKind.INTERNAL_FALLBACK)
        write(File(internal, "saves/th11/score.dat"), "scores")
        write(File(internal, "games/th11/thpatch/st01.msg"), "msg")

        val result = GameStorage.migrateGame(roots, "th11")

        // Saves already live at the resolved root: nothing to copy, no error.
        assertEquals(1, result.copiedFiles) // the overlay file only
        assertEquals("scores", File(internal, "saves/th11/score.dat").readText())
        assertEquals("msg", File(internal, "languages/th11/st01.msg").readText())
    }

    @Test
    fun `th06 translated archives migrate only behind an installed marker`() {
        val (roots, internal) = roots()
        // With a completed legacy install, the translated TH06 archives that
        // the old installer overwrote into the data folder follow the pack.
        write(File(internal, "games/th06/KOUMAKYO_TL.dat"), "translated")
        write(File(internal, "games/th06/thpatch/.installed"), "patch=lang_en\n")
        // Without one, a .dat in the game folder is the player's own data
        // file: migration must not claim it as a language file.
        write(File(internal, "games/th07/th07.dat"), "game-data")

        GameStorage.migrateGame(roots, "th06")
        GameStorage.migrateGame(roots, "th07")

        assertEquals("translated", File(roots.sharedRoot, "languages/th06/KOUMAKYO_TL.dat").readText())
        assertFalse(File(roots.sharedRoot, "languages/th07/th07.dat").exists())
    }

    @Test
    fun `one failed copy is reported and does not abort the rest`() {
        val (roots, internal) = roots()
        write(File(internal, "saves/th12/good.dat"), "good")
        write(File(internal, "saves/th12/sub/bad.dat"), "bad")
        val blockedDir = File(roots.sharedRoot, "saves/th12/sub")
        blockedDir.mkdirs()
        blockedDir.setWritable(false)
        try {
            val result = GameStorage.migrateGame(roots, "th12")
            assertTrue(result.errors.isNotEmpty())
            assertEquals("good", File(roots.sharedRoot, "saves/th12/good.dat").readText())
        } finally {
            blockedDir.setWritable(true)
        }
    }

    @Test
    fun `status lines report roots write checks and per game presence`() {
        val (roots, internal) = roots()
        write(File(internal, "saves/th20/last_error.txt"), "x")
        write(File(internal, "games/th20/thpatch/.installed"), "patch=lang_en\n")

        val lines = GameStorage.statusLines(roots, listOf("th20", "th19"))

        assertTrue(lines.any { it.startsWith("storage root:") })
        assertTrue(lines.any { it.startsWith("write check") && it.endsWith("ok") })
        assertTrue(lines.any { it.startsWith("th20:") && "marker=legacy" in it })
        assertTrue(lines.any { it.startsWith("th19:") && "marker=none" in it })
    }
}
