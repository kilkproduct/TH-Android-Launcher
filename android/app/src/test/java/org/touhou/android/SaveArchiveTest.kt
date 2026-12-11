package org.touhou.android

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * Pins what leaves and re-enters the app when a player exports their saves.
 *
 * Two things matter here and neither is cosmetic: the archive must not carry the game
 * data (it cannot be redistributed and it dwarfs the saves), and a file written by
 * someone else must not be able to land anywhere but a title's own directory.
 */
class SaveArchiveTest {

    @Rule
    @JvmField
    val temp = TemporaryFolder()

    private fun game(name: String, contents: String = "x"): java.io.File {
        val file = temp.newFile(name)
        file.writeText(contents)
        return file
    }

    @Test
    fun `scores replays and profiles are saves and the game archive is not`() {
        for (name in listOf("scoreth08.dat", "SCORETH06.DAT", "th08.cfg", "th8_01.rpy", "th10_02.RPY")) {
            assertTrue("$name must be a save", SaveArchive.isSaveFile(name))
        }
        for (name in listOf("th08.dat", "th08.pak", "thbgm.dat", "thbgmogg.dat", "msgothic.ttc", "th12.exe")) {
            assertFalse("$name must not be a save", SaveArchive.isSaveFile(name))
        }
        assertTrue(SaveArchive.isSaveDirectory("replay"))
        assertTrue(SaveArchive.isSaveDirectory("Replay"))
        assertFalse(SaveArchive.isSaveDirectory("snapshot"))
    }

    @Test
    fun `collect walks each title and its replay folder and skips everything else`() {
        val root = temp.newFolder("games")
        val th08 = java.io.File(root, "th08").apply { mkdirs() }
        java.io.File(th08, "scoreth08.dat").writeText("score")
        java.io.File(th08, "th08.cfg").writeText("cfg")
        java.io.File(th08, "th08.dat").writeText("game data")
        java.io.File(th08, "thbgm.dat").writeText("music")
        val replays = java.io.File(th08, "replay").apply { mkdirs() }
        java.io.File(replays, "th8_01.rpy").writeText("rpy")
        val th06 = java.io.File(root, "th06").apply { mkdirs() }
        java.io.File(th06, "scoreth06.dat").writeText("score")

        val entries = SaveArchive.collect(root)
        assertEquals(
            listOf(
                "th06/scoreth06.dat",
                "th08/replay/th8_01.rpy",
                "th08/scoreth08.dat",
                "th08/th08.cfg",
            ),
            entries.map { it.path }.sorted()
        )
        assertEquals(listOf("th06", "th08"), SaveArchive.titlesOf(entries))
    }

    @Test
    fun `an archive round trips back to the same bytes under the same paths`() {
        val score = game("scoreth08.dat", "high score 1234")
        val replay = game("th8_01.rpy", "replay bytes")
        val entries = listOf(
            SaveArchive.Entry("th08/scoreth08.dat", score),
            SaveArchive.Entry("th08/replay/th8_01.rpy", replay),
        )
        val out = ByteArrayOutputStream()
        SaveArchive.write(entries, out)

        val contents = SaveArchive.read(ByteArrayInputStream(out.toByteArray()))
        assertTrue(contents.rejected.isEmpty())
        assertEquals(2, contents.files.size)
        assertEquals("high score 1234", String(contents.files.first { it.first == "th08/scoreth08.dat" }.second))
        assertEquals("replay bytes", String(contents.files.first { it.first == "th08/replay/th8_01.rpy" }.second))
    }

    @Test
    fun `a hand made archive cannot write outside a title directory`() {
        // The archive is a plain zip, so anyone can build one. These are the paths that
        // must not be honoured: out of the games tree, into another app directory, or
        // over the game data itself.
        for (path in listOf(
            "../shared_prefs/org.touhou.android.xml",
            "/data/data/org.touhou.android/files/evil.dat",
            "th08/../../shared_prefs/x.xml",
            "th08/th08.dat",
            "th08/sub/scoreth08.dat",
            "unknown/scoreth08.dat",
            "th08/replay/../scoreth08.dat",
            "",
        )) {
            assertNull("$path must be refused", SaveArchive.safePathOf(path))
        }
        assertEquals("th08/scoreth08.dat", SaveArchive.safePathOf("th08/scoreth08.dat"))
        assertEquals("th08/scoreth08.dat", SaveArchive.safePathOf("/th08/scoreth08.dat"))
        assertEquals("th08/replay/th8_01.rpy", SaveArchive.safePathOf("th08/Replay/th8_01.rpy"))
    }

    @Test
    fun `read reports what it refused and restore writes only the rest`() {
        val zip = ByteArrayOutputStream()
        ZipOutputStream(zip).use { out ->
            out.putNextEntry(ZipEntry("th08/scoreth08.dat"))
            out.write("score".toByteArray())
            out.closeEntry()
            out.putNextEntry(ZipEntry("../../shared_prefs/evil.xml"))
            out.write("evil".toByteArray())
            out.closeEntry()
        }
        val contents = SaveArchive.read(ByteArrayInputStream(zip.toByteArray()))
        assertEquals(1, contents.files.size)
        assertEquals(listOf("../../shared_prefs/evil.xml"), contents.rejected)

        val root = temp.newFolder("restore")
        assertEquals(1, SaveArchive.restore(root, contents))
        assertEquals("score", java.io.File(root, "th08/scoreth08.dat").readText())
        assertFalse(java.io.File(root, "../../shared_prefs/evil.xml").exists())
    }

    @Test
    fun `an empty install exports nothing and says so`() {
        val root = temp.newFolder("empty")
        val entries = SaveArchive.collect(root)
        assertTrue(entries.isEmpty())

        val out = ByteArrayOutputStream()
        SaveArchive.write(entries, out)
        val contents = SaveArchive.read(ByteArrayInputStream(out.toByteArray()))
        assertTrue(contents.isEmpty)
        assertEquals("The file holds no saves.", SaveArchive.summary(contents))
    }

    @Test
    fun `the file name says what it holds and when it was taken`() {
        assertEquals("th08-saves-20261211-1350.zip", SaveArchive.archiveName(listOf("th08"), "20261211-1350"))
        assertEquals("all-titles-saves-20261211-1350.zip", SaveArchive.archiveName(listOf("th06", "th08"), "20261211-1350"))
        assertEquals("all-titles-saves-20261211-1350.zip", SaveArchive.archiveName(emptyList(), "20261211-1350"))
    }

    @Test
    fun `the summary names each title and how many files it brings`() {
        val contents = SaveArchive.Contents(
            files = listOf(
                "th06/scoreth06.dat" to ByteArray(1),
                "th08/scoreth08.dat" to ByteArray(1),
                "th08/th08.cfg" to ByteArray(1),
            ),
            rejected = emptyList(),
        )
        assertEquals("Ready to restore: th06 (1), th08 (2).", SaveArchive.summary(contents))
    }
}
