package org.touhou.android

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * The installer writes over live game archives, so what it writes, where,
 * what it verifies and what it refuses to write is pinned here against
 * stubbed downloads of repository packages (zips + SHA-256 manifest).
 */
class TranslationInstallerTest {

    @get:Rule
    val temporary = TemporaryFolder()

    private fun gameWith(gameId: String, vararg names: String): File {
        val dir = temporary.newFolder("games").also { File(it, gameId).mkdirs() }
        names.forEach { File(dir, "$gameId/$it").writeText("original") }
        return dir
    }

    /** Languages root beside the games root, kept outside it so path mistakes show. */
    private fun languages(root: File): File = File(root.parentFile, root.name + "_languages")

    /** Builds a package zip in a temp file; entries keep insertion order. */
    private fun zipFileOf(vararg entries: Pair<String, ByteArray>): File {
        val bytes = ByteArrayOutputStream().also { sink ->
            ZipOutputStream(sink).use { zip ->
                for ((name, data) in entries) {
                    zip.putNextEntry(ZipEntry(name))
                    zip.write(data)
                    zip.closeEntry()
                }
            }
        }.toByteArray()
        val file = temporary.newFile("package.zip")
        file.writeBytes(bytes)
        return file
    }

    private fun pkgFor(
        zip: File,
        patches: List<String> = listOf("lang_en"),
        file: String = "lang_en-package.zip",
        sha256: String = LanguageRepository.sha256HexOfFile(zip),
        sizeBytes: Long = zip.length(),
    ): LanguageRepository.PackageEntry = LanguageRepository.PackageEntry(
        file = file,
        sha256 = sha256,
        sizeBytes = sizeBytes,
        patches = patches,
        files = 0,
        verbatim = 0,
        diff = 0,
        unsupported = 0,
        jdiffExcluded = 0,
    )

    /** A download stub: serves [zip] bytes, after optionally failing [failures] times. */
    private class StubDownload(
        private val zip: File,
        private val failuresBeforeSuccess: List<Exception> = emptyList(),
    ) {
        val requested = mutableListOf<String>()
        private var failuresSeen = 0

        fun open(url: String): TranslationInstaller.Fetched {
            requested += url
            if (failuresSeen < failuresBeforeSuccess.size) {
                throw failuresBeforeSuccess[failuresSeen++]
            }
            val bytes = zip.readBytes()
            return TranslationInstaller.Fetched(bytes.inputStream(), bytes.size.toLong())
        }

        val attempts: Int get() = requested.size
    }

    private fun previousInstall(root: File, gameId: String, fileName: String, content: String) {
        val overlay = File(languages(root), gameId).also { it.mkdirs() }
        File(overlay, fileName).writeText(content)
        File(overlay, ".installed").writeText("patch=lang_en\nfiles=1\n")
    }

    // Fixtures use ASCII archive names on purpose. The host filesystem in CI does
    // not necessarily use UTF-8 for file names, so a non-ASCII fixture would be
    // testing the runner's locale; Android itself always stores names as UTF-8 and
    // non-ASCII mapping is pinned with plain strings in ThcrapPatchTest instead.
    @Test
    fun `installs a th07 package with conversion, marker and skipped counts`() {
        val root = gameWith("th07")
        val zip = zipFileOf(
            "th07/th07logo.jpg" to "translated-logo".toByteArray(),
            "th07/musiccmt.js" to """{"1":["@","Title theme"],"2":["@","Stage 1"]}""".toByteArray(),
            "th07/spells.js" to "// script".toByteArray(),
            "th07/st01.msg.jdiff" to "{}".toByteArray(),
            "stringdefs.js" to "// shared".toByteArray(),
        )
        val pkg = pkgFor(zip, patches = listOf("nmlgc/base_tsa", "lang_en"))
        val server = StubDownload(zip)
        val installer = TranslationInstaller(root, languages(root), open = server::open)

        val outcome = installer.downloadAndInstallPackage(
            "th07", LanguageRepository.REPOSITORY_BASE, pkg, "lang_en",
        )

        assertEquals(
            "https://raw.githubusercontent.com/kilkproduct/TH-Android-Launcher/language-data/languages/lang_en-package.zip",
            server.requested.single(),
        )
        assertEquals(listOf("th07logo.jpg", "musiccmt.js", "st01.msg.jdiff"), outcome.installed)
        assertEquals(2, outcome.skippedUnsupported)
        assertEquals(listOf("nmlgc/base_tsa", "lang_en"), outcome.patchIds)
        val langRoot = languages(root)
        assertEquals("translated-logo", File(langRoot, "th07/th07logo.jpg").readText())
        assertFalse(File(langRoot, "th07/spells.js").exists())
        // Dialogue diffs install into the overlay for the engine to apply.
        assertTrue(File(langRoot, "th07/st01.msg.jdiff").isFile)
        // musiccmt.js converts to the musiccmt.txt TH07 reads.
        val txt = File(langRoot, "th07/musiccmt.txt")
        assertTrue(txt.isFile)
        assertTrue(txt.readText().contains("Title theme"))
        // No staging, backup or temp zip survives a successful install.
        assertFalse(File(langRoot, "th07/.lang-staging").exists())
        assertFalse(File(langRoot, "th07/.thpatch-old").exists())
        assertFalse(File(langRoot, "th07/.incoming-lang_en-package.zip").exists())
        val marker = File(langRoot, "th07/.installed").readText()
        assertTrue("patch=lang_en" in marker)
        assertTrue("deps=nmlgc/base_tsa" in marker)
        assertTrue("files=3" in marker)
        assertTrue("skipped=2" in marker)
        assertTrue("source=language-repository" in marker)
        assertTrue("sha256=${LanguageRepository.sha256HexOfFile(zip)}" in marker)
    }

    @Test
    fun `the archive spelling already on disk wins for th06`() {
        val root = gameWith("th06", "KOUMAKYO_ED.DAT")
        val zip = zipFileOf(
            "KOUMAKYO_TL.dat" to "translated-tl".toByteArray(),
            "TH06_ED.dat" to "translated-ed".toByteArray(),
        )
        val installer = TranslationInstaller(root, languages(root))

        val outcome = installer.installPackage(
            "th06", "lang_en", zip, LanguageRepository.sha256HexOfFile(zip), listOf("lang_en"),
        )

        // The ED file keeps the spelling already on disk, so the engine finds one
        // archive per role rather than two candidates.
        assertEquals(listOf("KOUMAKYO_TL.dat", "KOUMAKYO_ED.DAT"), outcome.installed)
        assertEquals("translated-tl", File(languages(root), "th06/KOUMAKYO_TL.dat").readText())
        assertEquals("translated-ed", File(languages(root), "th06/KOUMAKYO_ED.DAT").readText())
        assertTrue(File(languages(root), "th06/.installed").isFile)
    }

    @Test
    fun `a SHA-256 mismatch is retried then refuses the whole install`() {
        // The manifest promises one digest; the server keeps delivering
        // different bytes (corruption or tampering). Length alone used to
        // accept this. Now: retry, then fail loud, previous pack untouched.
        val root = gameWith("th07")
        previousInstall(root, "th07", "th07logo.jpg", "previous-logo")
        val zip = zipFileOf("th07/th07logo.jpg" to "evil-logo-bytes".toByteArray())
        val pkg = pkgFor(zip, sha256 = "0".repeat(64))
        val server = StubDownload(zip)
        val installer = TranslationInstaller(root, languages(root), open = server::open, retryDelayMs = 0)

        val failure = runCatching {
            installer.downloadAndInstallPackage(
                "th07", LanguageRepository.REPOSITORY_BASE, pkg, "lang_en",
            )
        }

        assertTrue(failure.isFailure)
        assertTrue(failure.exceptionOrNull()!!.message!!.contains("Checksum mismatch"))
        assertEquals(TranslationInstaller.MAX_DOWNLOAD_ATTEMPTS, server.attempts)
        assertEquals("previous-logo", File(languages(root), "th07/th07logo.jpg").readText())
        assertEquals(
            "patch=lang_en\nfiles=1\n",
            File(languages(root), "th07/.installed").readText(),
        )
        assertFalse(File(languages(root), "th07/.lang-staging").exists())
    }

    @Test
    fun `installPackage refuses a zip whose hash does not match before extracting`() {
        val root = gameWith("th07")
        val zip = zipFileOf("th07/th07logo.jpg" to "logo".toByteArray())
        val installer = TranslationInstaller(root, languages(root))

        val failure = runCatching {
            installer.installPackage("th07", "lang_en", zip, "f".repeat(64), listOf("lang_en"))
        }

        assertTrue(failure.isFailure)
        assertTrue(failure.exceptionOrNull()!!.message!!.contains("Checksum mismatch"))
        assertFalse(File(languages(root), "th07/th07logo.jpg").exists())
        assertFalse(File(languages(root), "th07/.installed").exists())
    }

    @Test
    fun `a recoverable HTTP 500 is retried and the install then succeeds`() {
        val root = gameWith("th07")
        val zip = zipFileOf("th07/th07logo.jpg" to "logo".toByteArray())
        val pkg = pkgFor(zip)
        val server = StubDownload(zip, failuresBeforeSuccess = listOf(IOException("HTTP 500 for x")))
        val installer = TranslationInstaller(root, languages(root), open = server::open, retryDelayMs = 0)

        val outcome = installer.downloadAndInstallPackage(
            "th07", LanguageRepository.REPOSITORY_BASE, pkg, "lang_en",
        )

        assertEquals(listOf("th07logo.jpg"), outcome.installed)
        assertEquals(2, server.attempts)
        assertEquals("logo", File(languages(root), "th07/th07logo.jpg").readText())
        assertTrue(File(languages(root), "th07/.installed").isFile)
    }

    @Test
    fun `a 404 is not retried`() {
        val root = gameWith("th07")
        val zip = zipFileOf("th07/th07logo.jpg" to "logo".toByteArray())
        val pkg = pkgFor(zip)
        val server = StubDownload(zip, failuresBeforeSuccess = listOf(IOException("HTTP 404 for x")))
        // A second planned failure would surface if the 404 were retried.
        val installer = TranslationInstaller(root, languages(root), open = server::open, retryDelayMs = 0)

        val failure = runCatching {
            installer.downloadAndInstallPackage(
                "th07", LanguageRepository.REPOSITORY_BASE, pkg, "lang_en",
            )
        }

        assertTrue(failure.isFailure)
        assertEquals(1, server.attempts)
        assertFalse(File(languages(root), "th07/.installed").exists())
    }

    @Test
    fun `a truncated package body is refused instead of stored as complete`() {
        // The server declares more bytes than the connection delivers:
        // HTTP reports a clean EOF, so only the length check can tell an
        // interrupted transfer from a complete package.
        val root = gameWith("th07")
        previousInstall(root, "th07", "th07logo.jpg", "previous-logo")
        val zip = zipFileOf("th07/th07logo.jpg" to "logo".toByteArray())
        val pkg = pkgFor(zip)
        val truncated: (String) -> TranslationInstaller.Fetched = { _ ->
            val bytes = zip.readBytes()
            TranslationInstaller.Fetched(bytes.inputStream(), bytes.size + 500L)
        }
        val installer = TranslationInstaller(root, languages(root), open = truncated, retryDelayMs = 0)

        val failure = runCatching {
            installer.downloadAndInstallPackage(
                "th07", LanguageRepository.REPOSITORY_BASE, pkg, "lang_en",
            )
        }

        assertTrue(failure.isFailure)
        assertTrue(
            "was: ${failure.exceptionOrNull()!!.message}",
            failure.exceptionOrNull()!!.message!!.contains("truncated"),
        )
        assertEquals("previous-logo", File(languages(root), "th07/th07logo.jpg").readText())
        assertFalse(File(languages(root), "th07/.lang-staging").exists())
    }

    @Test
    fun `a corrupt package leaves the previous install exactly as it was`() {
        // Staging keeps generations apart: a package that cannot even be
        // opened (truncated central directory) must not touch the live
        // pack or its marker, and staging must be cleaned up.
        val root = gameWith("th07")
        previousInstall(root, "th07", "th07logo.jpg", "previous-logo")
        val good = zipFileOf("th07/th07logo.jpg" to "new-logo".toByteArray())
        val corrupt = temporary.newFile("corrupt.zip")
        corrupt.writeBytes(good.readBytes().copyOfRange(0, good.length().toInt() / 2))
        val installer = TranslationInstaller(root, languages(root))

        val failure = runCatching {
            installer.installPackage(
                "th07", "lang_en", corrupt,
                LanguageRepository.sha256HexOfFile(corrupt), listOf("lang_en"),
            )
        }

        assertTrue(failure.isFailure)
        assertEquals("previous-logo", File(languages(root), "th07/th07logo.jpg").readText())
        assertEquals(
            "patch=lang_en\nfiles=1\n",
            File(languages(root), "th07/.installed").readText(),
        )
        assertFalse(File(languages(root), "th07/.lang-staging").exists())
        assertFalse(File(languages(root), "th07/.thpatch-old").exists())
    }

    @Test
    fun `unsafe zip entry names fail the install and write nothing outside staging`() {
        val root = gameWith("th07")
        previousInstall(root, "th07", "th07logo.jpg", "previous-logo")
        val zip = zipFileOf(
            "th07/th07logo.jpg" to "new-logo".toByteArray(),
            "../evil.png" to "evil".toByteArray(),
        )
        val installer = TranslationInstaller(root, languages(root))

        val failure = runCatching {
            installer.installPackage(
                "th07", "lang_en", zip,
                LanguageRepository.sha256HexOfFile(zip), listOf("lang_en"),
            )
        }

        assertTrue(failure.isFailure)
        assertTrue(failure.exceptionOrNull()!!.message!!.contains("unsafe"))
        assertEquals("previous-logo", File(languages(root), "th07/th07logo.jpg").readText())
        assertFalse(File(languages(root), "evil.png").exists())
        assertFalse(File(root.parentFile, "evil.png").exists())
    }

    @Test
    fun `installing into a game that was never imported is refused before any download`() {
        val root = temporary.newFolder("games")
        val zip = zipFileOf("th06/title02.png" to "x".toByteArray())
        val pkg = pkgFor(zip)
        var opened = 0
        val installer = TranslationInstaller(root, languages(root), open = { url ->
            opened++
            StubDownload(zip).open(url)
        })

        val failure = runCatching {
            installer.downloadAndInstallPackage(
                "th06", LanguageRepository.REPOSITORY_BASE, pkg, "lang_en",
            )
        }

        assertTrue(failure.isFailure)
        assertEquals(0, opened)
    }

    @Test
    fun `a package with nothing loadable is reported, not installed`() {
        val root = gameWith("th07")
        val zip = zipFileOf("th07/spells.js" to "// script".toByteArray())
        val installer = TranslationInstaller(root, languages(root))

        val failure = runCatching {
            installer.installPackage(
                "th07", "lang_pt", zip,
                LanguageRepository.sha256HexOfFile(zip), listOf("lang_pt"),
            )
        }

        assertTrue(failure.isFailure)
        assertTrue(failure.exceptionOrNull()!!.message!!.contains("no files"))
        assertFalse(File(languages(root), "th07/.installed").exists())
    }

    @Test
    fun `an empty package is reported, not installed`() {
        // A package carrying no entries the launcher can load (e.g. the
        // scripts-only upstream shape): installing it must say so, not
        // succeed under an empty success marker.
        val root = gameWith("th15")
        val zip = zipFileOf()
        val installer = TranslationInstaller(root, languages(root))

        val failure = runCatching {
            installer.installPackage(
                "th15", "lang_pt", zip,
                LanguageRepository.sha256HexOfFile(zip), listOf("lang_pt"),
            )
        }

        assertTrue(failure.isFailure)
        assertTrue(failure.exceptionOrNull()!!.message!!.contains("no files"))
        assertFalse(File(languages(root), "th15/.installed").exists())
    }

    @Test
    fun `progress reports download totals then install totals`() {
        val root = gameWith("th07")
        val zip = zipFileOf(
            "th07/a.png" to "aaaa".toByteArray(),
            "th07/b.png" to "bbbbbb".toByteArray(),
        )
        val pkg = pkgFor(zip)
        val server = StubDownload(zip)
        val installer = TranslationInstaller(root, languages(root), open = server::open, retryDelayMs = 0)
        val reports = mutableListOf<Triple<String, Long, Long>>()

        installer.downloadAndInstallPackage(
            "th07", LanguageRepository.REPOSITORY_BASE, pkg, "lang_en",
        ) { message, transferred, total -> reports += Triple(message, transferred, total) }

        val downloads = reports.filter { it.first.startsWith("Downloading") }
        assertTrue(downloads.isNotEmpty())
        assertTrue(downloads.all { it.third == zip.length() })
        assertEquals(zip.length(), downloads.last().second)
        val installs = reports.filter { it.first.startsWith("Installing") }
        assertTrue(installs.isNotEmpty())
        assertEquals(10L, installs.last().third)
        assertEquals(10L, installs.last().second)
    }

    @Test
    fun `enables game_text = en in TH08 port cfg without overwriting other settings`() {
        val saves = temporary.newFolder("saves_th08")
        val cfg = File(saves, "port.cfg")
        cfg.writeText("vsync = true\ngame_text = ja\nvolume = 80\n")

        Th08PatchNative.enableEnglishInPortConfig(saves)

        val lines = cfg.readLines()
        assertTrue("vsync = true" in lines)
        assertTrue("game_text = en" in lines)
        assertTrue("volume = 80" in lines)
        assertEquals(1, lines.count { it.startsWith("game_text") })
    }

    @Test
    fun `a patch file past the size cap is refused instead of buffered whole`() {
        // A server that never stops sending would otherwise be buffered until the
        // process died, so the cap has to fail the read rather than the device.
        val endless = object : InputStream() {
            override fun read(): Int = 0x41
            override fun read(b: ByteArray, off: Int, len: Int): Int {
                java.util.Arrays.fill(b, off, off + len, 0x41.toByte())
                return len
            }
        }
        val installer = TranslationInstaller(temporary.newFolder("games_oversized"), File("unused-languages"), open = {
            throw IOException("unused")
        })

        val failure = runCatching { installer.readBounded(endless, 16L) }

        assertTrue(failure.isFailure)
        val reason = failure.exceptionOrNull()
        assertTrue(reason is IOException)
        assertTrue(reason!!.message!!.contains("16"))
    }

    @Test
    fun `a patch file exactly at the size cap is accepted`() {
        val installer = TranslationInstaller(temporary.newFolder("games_at_cap"), File("unused-languages"), open = {
            throw IOException("unused")
        })

        val bytes = installer.readBounded("1234567890abcdef".byteInputStream(), 16L)

        assertEquals(16, bytes.size)
    }
}
