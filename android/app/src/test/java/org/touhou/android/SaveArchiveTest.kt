package org.touhou.android

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * Pins what leaves and re-enters the app when a player exports or restores saves.
 *
 * The rules that matter: an archive is a per-game (or export-all) zip with a
 * `manifest.json` declaring every file's size and CRC32; restoring verifies
 * before it writes, parks a pre-restore backup, and confines every write to
 * the owning game's own save directory; and a file written by someone else
 * must never land outside a title's directory. Legacy `manifest.txt`
 * archives (v1, no checksums) still import.
 */
class SaveArchiveTest {

    @Rule
    @JvmField
    val temp = TemporaryFolder()

    private fun writeFile(root: File, rel: String, contents: String): File =
        File(root, rel).apply {
            parentFile?.mkdirs()
            writeText(contents)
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
    fun `collect preserves names and directory structures verbatim`() {
        // The engine decides what progress looks like (score files, unlock
        // blobs, nested replay folders); the backup must carry whatever is
        // there, in place — minus diagnostics litter the engine rewrites.
        val root = temp.newFolder("saves")
        writeFile(root, "th08/scoreth08.dat", "score")
        writeFile(root, "th08/th08.cfg", "cfg")
        writeFile(root, "th08/replay/th8_01.rpy", "rpy")
        writeFile(root, "th08/data/unlock_blob.bin", "blob")
        writeFile(root, "th08/last_error.txt", "diagnostics, not progress")
        writeFile(root, "th08/half.migrating", "temp")
        writeFile(root, "th06/scoreth06.dat", "score")
        writeFile(root, "notes/readme.txt", "not a game directory")

        val entries = SaveArchive.collect(root)
        assertEquals(
            listOf(
                "th06/scoreth06.dat",
                "th08/data/unlock_blob.bin",
                "th08/replay/th8_01.rpy",
                "th08/scoreth08.dat",
                "th08/th08.cfg",
            ),
            entries.map { it.path }.sorted()
        )
        assertEquals(listOf("th06", "th08"), SaveArchive.titlesOf(entries))

        // Per-game narrowing for single-title backups.
        assertEquals(
            listOf("th08/data/unlock_blob.bin", "th08/replay/th8_01.rpy", "th08/scoreth08.dat", "th08/th08.cfg"),
            SaveArchive.collect(root, listOf("th08")).map { it.path }.sorted()
        )
    }

    @Test
    fun `a v2 archive round trips with its manifest`() {
        val root = temp.newFolder("saves")
        writeFile(root, "th08/scoreth08.dat", "high score 1234")
        writeFile(root, "th08/replay/th8_01.rpy", "replay bytes")
        val entries = SaveArchive.collect(root, listOf("th08"))
        val out = ByteArrayOutputStream()
        SaveArchive.write(entries, out, gameId = "th08", createdAt = "2026-12-19T12:00:00Z")

        val contents = SaveArchive.read(ByteArrayInputStream(out.toByteArray()))
        assertTrue(contents.rejected.isEmpty())
        assertTrue(contents.checksumFailures.isEmpty())
        assertTrue(contents.missingDeclared.isEmpty())
        assertEquals(2, contents.files.size)
        assertEquals("high score 1234", String(contents.files.first { it.first == "th08/scoreth08.dat" }.second))
        val manifest = contents.manifest
        assertNotNull(manifest)
        assertEquals(2, manifest!!.formatVersion)
        assertEquals("th08", manifest.gameId)
        assertEquals("2026-12-19T12:00:00Z", manifest.createdAt)
        assertEquals(listOf("th08"), manifest.titles)
        assertFalse(manifest.legacy)
    }

    @Test
    fun `a hand made archive cannot write outside a title save directory`() {
        // The archive is a plain zip, so anyone can build one. These paths
        // must not be honoured: out of the saves tree, into another app
        // directory, under an unknown title, or at the manifest itself.
        for (path in listOf(
            "../shared_prefs/org.touhou.android.xml",
            "/data/data/org.touhou.android/files/evil.dat",
            "th08/../../shared_prefs/x.xml",
            "unknown/scoreth08.dat",
            "th08/replay/../scoreth08.dat",
            "th08/manifest.json",
            "th08/last_error.txt",
            "",
        )) {
            assertNull("$path must be refused", SaveArchive.safePathOf(path))
        }
        assertEquals("th08/scoreth08.dat", SaveArchive.safePathOf("th08/scoreth08.dat"))
        assertEquals("th08/scoreth08.dat", SaveArchive.safePathOf("/th08/scoreth08.dat"))
        // Structure below the title is preserved; the replay folder is
        // canonicalised to the lowercase name engines open.
        assertEquals("th08/sub/deep/file.bin", SaveArchive.safePathOf("th08/sub/deep/file.bin"))
        assertEquals("th08/replay/th8_01.rpy", SaveArchive.safePathOf("th08/Replay/th8_01.rpy"))
    }

    @Test
    fun `read reports what it refused and restore writes only the rest`() {
        val zip = ByteArrayOutputStream()
        ZipOutputStream(zip).use { out ->
            out.putNextEntry(ZipEntry("manifest.txt"))
            out.write("touhou-launcher-saves=1\ntitles=th08\nfiles=1\n".toByteArray())
            out.closeEntry()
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
        assertTrue(contents.manifest!!.legacy)

        val root = temp.newFolder("restore")
        assertEquals(1, SaveArchive.restore(root, contents))
        assertEquals("score", File(root, "th08/scoreth08.dat").readText())
        assertFalse(File(root, "../../shared_prefs/evil.xml").exists())
    }

    @Test
    fun `a tampered archive fails verification and restores nothing`() {
        // Declared CRC is for "good", the zip carries "bad!": same length,
        // wrong bytes. The validated restore must refuse wholesale.
        val zip = ByteArrayOutputStream()
        ZipOutputStream(zip).use { out ->
            val manifest = """{"format":"touhou-launcher-saves","formatVersion":2,"gameId":"th08","createdAt":"2026-12-19T00:00:00Z","titles":["th08"],"files":[{"path":"th08/scoreth08.dat","size":4,"crc32":${SaveArchive.crc32Of("good".toByteArray())}}]}"""
            out.putNextEntry(ZipEntry("manifest.json"))
            out.write(manifest.toByteArray())
            out.closeEntry()
            out.putNextEntry(ZipEntry("th08/scoreth08.dat"))
            out.write("bad!".toByteArray())
            out.closeEntry()
        }
        val contents = SaveArchive.read(ByteArrayInputStream(zip.toByteArray()))
        assertEquals(listOf("th08/scoreth08.dat"), contents.checksumFailures)

        val saves = temp.newFolder("saves")
        writeFile(saves, "th08/scoreth08.dat", "live-score")
        val failure = runCatching {
            SaveArchive.restoreValidated(saves, temp.newFolder("backups"), contents, "20261219-1200")
        }
        assertTrue(failure.isFailure)
        assertTrue(failure.exceptionOrNull()!!.message!!.contains("did not verify"))
        assertEquals("live-score", File(saves, "th08/scoreth08.dat").readText())
    }

    @Test
    fun `a manifest declaring files the zip lacks refuses the restore`() {
        val zip = ByteArrayOutputStream()
        ZipOutputStream(zip).use { out ->
            val manifest = """{"format":"touhou-launcher-saves","formatVersion":2,"gameId":null,"createdAt":"2026-12-19T00:00:00Z","titles":["th08"],"files":[{"path":"th08/scoreth08.dat","size":4,"crc32":${SaveArchive.crc32Of("good".toByteArray())}},{"path":"th08/th08.cfg","size":3,"crc32":123}]}"""
            out.putNextEntry(ZipEntry("manifest.json"))
            out.write(manifest.toByteArray())
            out.closeEntry()
            out.putNextEntry(ZipEntry("th08/scoreth08.dat"))
            out.write("good".toByteArray())
            out.closeEntry()
        }
        val contents = SaveArchive.read(ByteArrayInputStream(zip.toByteArray()))
        assertEquals(listOf("th08/th08.cfg"), contents.missingDeclared)

        val saves = temp.newFolder("saves")
        val failure = runCatching {
            SaveArchive.restoreValidated(saves, temp.newFolder("backups"), contents, "20261219-1200")
        }
        assertTrue(failure.isFailure)
        assertFalse(File(saves, "th08/scoreth08.dat").exists())
    }

    @Test
    fun `an archive without a manifest is not a save backup`() {
        val zip = ByteArrayOutputStream()
        ZipOutputStream(zip).use { out ->
            out.putNextEntry(ZipEntry("th08/scoreth08.dat"))
            out.write("score".toByteArray())
            out.closeEntry()
        }
        val contents = SaveArchive.read(ByteArrayInputStream(zip.toByteArray()))
        assertNull(contents.manifest)
        val failure = runCatching {
            SaveArchive.restoreValidated(temp.newFolder("saves"), temp.newFolder("backups"), contents, "s")
        }
        assertTrue(failure.isFailure)
        assertTrue(failure.exceptionOrNull()!!.message!!.contains("no manifest"))
    }

    @Test
    fun `validated restore parks a pre restore backup and stays per game`() {
        val saves = temp.newFolder("saves")
        val backups = temp.newFolder("backups")
        writeFile(saves, "th08/scoreth08.dat", "old-score")
        writeFile(saves, "th06/scoreth06.dat", "th06-score")

        val source = temp.newFolder("source")
        writeFile(source, "th08/scoreth08.dat", "new-score")
        writeFile(source, "th08/th08.cfg", "new-cfg")
        val out = ByteArrayOutputStream()
        SaveArchive.write(SaveArchive.collect(source), out, gameId = "th08")
        val contents = SaveArchive.read(ByteArrayInputStream(out.toByteArray()))

        val outcome = SaveArchive.restoreValidated(saves, backups, contents, "20261219-1200")

        assertEquals(2, outcome.written)
        assertEquals("new-score", File(saves, "th08/scoreth08.dat").readText())
        assertEquals("new-cfg", File(saves, "th08/th08.cfg").readText())
        // The other game's saves are untouched by a th08 backup.
        assertEquals("th06-score", File(saves, "th06/scoreth06.dat").readText())
        // The pre-restore backup holds exactly what was replaced.
        val safety = outcome.preRestoreBackup
        assertNotNull(safety)
        assertEquals("pre-restore-20261219-1200.zip", safety!!.name)
        val safetyContents = safety.inputStream().use { SaveArchive.read(it) }
        assertEquals("old-score", String(safetyContents.files.first { it.first == "th08/scoreth08.dat" }.second))
        assertEquals(listOf("th08"), safetyContents.titles())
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
        val failure = runCatching {
            SaveArchive.restoreValidated(root, temp.newFolder("backups"), contents, "s")
        }
        assertTrue(failure.isFailure)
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

    @Test
    fun `backups listing is newest first zips only`() {
        val backups = temp.newFolder("backups")
        val older = writeFile(backups, "th08-saves-20261218-1200.zip", "x")
        val newer = writeFile(backups, "th08-saves-20261219-1200.zip", "y")
        writeFile(backups, "notes.txt", "not a backup")
        older.setLastModified(1_000L)
        newer.setLastModified(2_000L)
        assertEquals(listOf(newer, older), SaveArchive.listBackups(backups))
    }

    @Test
    fun `restore refuses a newer format version`() {
        val zip = ByteArrayOutputStream()
        ZipOutputStream(zip).use { out ->
            out.putNextEntry(ZipEntry("manifest.json"))
            out.write("""{"format":"touhou-launcher-saves","formatVersion":99,"titles":[],"files":[]}""".toByteArray())
            out.closeEntry()
        }
        try {
            SaveArchive.read(ByteArrayInputStream(zip.toByteArray()))
            fail("a future format must be refused, not half-read")
        } catch (expected: java.io.IOException) {
            assertTrue(expected.message!!.contains("newer"))
        }
    }
}
