package org.touhou.android

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * Pins where a save actually lives, and that export and restore look there.
 *
 * Every game activity hands its native host `<files>/saves/thXX`, and that is the only
 * directory a title ever writes progress to: `<files>/games/thXX` holds the imported
 * game data, which cannot be redistributed and is not progress. Export used to collect
 * from `games/`, found no saves in any install, and answered with "no saves to export
 * yet" -- so the button looked like it did nothing, which is exactly how it was
 * reported. Restore had the same root, so an imported archive would have been written
 * into the data directory where no title looks for it.
 *
 * The rules are split so the directory question is answered in one place: [SaveArchive.savesRoot].
 */
class SaveRootsTest {

    @Rule
    @JvmField
    val temp = TemporaryFolder()

    @Test
    fun `the save root is the directory the game activities write to`() {
        val files = temp.newFolder("files")
        assertEquals("saves", SaveArchive.SAVES_DIRECTORY)
        assertEquals(File(files, "saves"), SaveArchive.savesRoot(files))
        assertEquals(
            File(files, "saves/th14").path,
            File(SaveArchive.savesRoot(files), "th14").path,
        )
    }

    @Test
    fun `every title keeps its saves under the save root and none under the data root`() {
        val directories = listOf(
            Th06LaunchConfig.SAVE_RELATIVE_DIR,
            Th075LaunchConfig.SAVE_RELATIVE_DIR,
            Th08LaunchConfig.SAVE_RELATIVE_DIR,
            Th09LaunchConfig.SAVE_RELATIVE_DIR,
            Th10LaunchConfig.SAVE_RELATIVE_DIR,
            Th11LaunchConfig.SAVE_RELATIVE_DIR,
            Th12LaunchConfig.SAVE_RELATIVE_DIR,
            Th13LaunchConfig.SAVE_RELATIVE_DIR,
            Th14LaunchConfig.SAVE_RELATIVE_DIR,
            Th15LaunchConfig.SAVE_RELATIVE_DIR,
            Th16LaunchConfig.SAVE_RELATIVE_DIR,
            Th17LaunchConfig.SAVE_RELATIVE_DIR,
            Th19LaunchConfig.SAVE_RELATIVE_DIR,
            Th20LaunchConfig.SAVE_RELATIVE_DIR,
        )
        for (relative in directories) {
            assertTrue(
                "$relative is not inside ${SaveArchive.SAVES_DIRECTORY}/",
                relative.startsWith(SaveArchive.SAVES_DIRECTORY + "/"),
            )
            assertFalse("$relative is in the game-data root", relative.startsWith("games/"))
        }
        assertEquals("one directory per title", directories.size, directories.distinct().size)
    }

    @Test
    fun `export collects what the games wrote and nothing from the data root`() {
        val files = temp.newFolder("files")
        val saves = SaveArchive.savesRoot(files).apply { mkdirs() }
        val data = File(files, "games").apply { mkdirs() }
        for (relative in listOf(Th08LaunchConfig.SAVE_RELATIVE_DIR, Th14LaunchConfig.SAVE_RELATIVE_DIR)) {
            val directory = File(files, relative).apply { mkdirs() }
            File(directory, "score.dat").writeText("score")
            File(directory, "th.cfg").writeText("cfg")
            File(directory, "replay").mkdirs()
            File(directory, "replay/rep_01.rpy").writeText("rpy")
        }
        File(data, "th14").mkdirs()
        File(data, "th14/th14.dat").writeText("game data")

        val entries = SaveArchive.collect(saves)
        assertEquals("three files per title", 6, entries.size)
        assertTrue(
            "every entry is keyed by title",
            entries.all { it.path.startsWith("th08/") || it.path.startsWith("th14/") },
        )
        assertEquals(listOf("th08", "th14"), SaveArchive.titlesOf(entries))
        // collect() walks whatever root it is handed, preserving structure;
        // the discipline that keeps game data out of backups is the caller
        // passing the saves root (GameStorage), which the assertions above
        // and the export path pin — never games/.
        assertEquals(
            listOf("th14/th14.dat"),
            SaveArchive.collect(data).map { it.path },
        )
    }

    @Test
    fun `restore writes into the save root so the title finds its progress`() {
        val files = temp.newFolder("files")
        val saves = SaveArchive.savesRoot(files)
        val contents = SaveArchive.Contents(
            files = listOf("th14/score.dat" to "restored".toByteArray()),
            rejected = emptyList(),
        )

        assertEquals(1, SaveArchive.restore(saves, contents))
        assertEquals("restored", File(saves, "th14/score.dat").readText())
        assertFalse("nothing lands in the game-data root", File(files, "games/th14/score.dat").exists())
    }
}
