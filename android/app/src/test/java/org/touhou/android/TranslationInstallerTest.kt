package org.touhou.android

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.io.InputStream

/**
 * The installer writes over live game archives, so what it writes, where, and
 * what it refuses to write is pinned here against a stub server.
 */
class TranslationInstallerTest {

    @get:Rule
    val temporary = TemporaryFolder()

    private val manifest = """
        {
          "id": "lang_en",
          "title": "English",
          "games": ["th06"],
          "files": ["KOUMAKYO_TL.dat", "TH06_ED.dat"]
        }
    """.trimIndent()

    /** Serves canned bodies per path and records what was asked for. */
    private class StubServer(
        private val bodies: Map<String, String>,
        /** Declared Content-Length overrides, to simulate truncated bodies. */
        private val declaredLengths: Map<String, Long> = emptyMap(),
    ) {
        val requested = mutableListOf<String>()
        fun open(url: String): TranslationInstaller.Fetched {
            requested += url
            val path = url.substringAfter("https://srv.thpatch.net/")
            val body = bodies[path] ?: throw IOException("404 $path")
            val bytes = body.toByteArray()
            return TranslationInstaller.Fetched(
                bytes.inputStream(),
                declaredLengths[path] ?: bytes.size.toLong()
            )
        }
    }

    private fun gameWith(vararg names: String): File {
        val dir = temporary.newFolder("games").also { File(it, "th06").mkdirs() }
        names.forEach { File(dir, "th06/$it").writeText("original") }
        return dir
    }

    /** Languages root beside the games root, kept outside it so path mistakes show. */
    private fun languages(root: File): File = File(root.parentFile, root.name + "_languages")

    // Fixtures use ASCII archive names on purpose. The host filesystem in CI does
    // not necessarily use UTF-8 for file names, so a non-ASCII fixture would be
    // testing the runner's locale; Android itself always stores names as UTF-8 and
    // non-ASCII mapping is pinned with plain strings in ThcrapPatchTest instead.
    @Test
    fun `installs patch archives over the files the engine opens`() {
        val root = gameWith("KOUMAKYO_TL.dat", "KOUMAKYO_ED.DAT", "KOUMAKYO_CM.dat")
        val server = StubServer(
            mapOf(
                "thpatch/lang_en/patch.js" to manifest,
                "thpatch/lang_en/KOUMAKYO_TL.dat" to "translated-tl",
                "thpatch/lang_en/TH06_ED.dat" to "translated-ed"
            )
        )
        val installer = TranslationInstaller(root, languages(root), open = server::open)

        val patch = installer.patch("thpatch", "lang_en")
        val outcome = installer.install("th06", patch)

        // The ED file keeps the spelling already on disk, so the engine finds one
        // archive per role rather than two candidates.
        assertEquals(listOf("KOUMAKYO_TL.dat", "KOUMAKYO_ED.DAT"), outcome.installed)
        assertEquals(listOf("lang_en"), outcome.patchIds)
        assertEquals(0, outcome.skippedUnsupported)
        assertEquals("translated-tl", File(languages(root), "th06/KOUMAKYO_TL.dat").readText())
        assertEquals("translated-ed", File(languages(root), "th06/KOUMAKYO_ED.DAT").readText())
        assertEquals("original", File(root, "th06/KOUMAKYO_CM.dat").readText())
        // The manifest is fetched, never written into the game directory.
        assertFalse(File(root, "th06/patch.js").exists())
        // No temporary file survives a successful install.
        val leftovers = File(root, "th06").listFiles()?.count { it.name.startsWith(".incoming") } ?: 0
        assertEquals(0, leftovers)
        assertFalse(File(languages(root), "th06/.lang-staging").exists())
    }

    @Test
    fun `a failed download leaves the original archive untouched`() {
        val root = gameWith("KOUMAKYO_TL.dat")
        val server = StubServer(
            mapOf("thpatch/lang_en/patch.js" to manifest) // archive bodies missing
        )
        val installer = TranslationInstaller(root, languages(root), open = server::open)

        val failure = runCatching { installer.install("th06", installer.patch("thpatch", "lang_en")) }
        assertTrue(failure.isFailure)
        assertEquals("original", File(root, "th06/KOUMAKYO_TL.dat").readText())
        assertFalse(File(root, "th06/.incoming-KOUMAKYO_TL.dat").exists())
    }

    @Test
    fun `installing into a game that was never imported is refused`() {
        val root = temporary.newFolder("games")
        val server = StubServer(mapOf("thpatch/lang_en/patch.js" to manifest))
        val installer = TranslationInstaller(root, languages(root), open = server::open)

        val failure = runCatching { installer.install("th06", installer.patch("thpatch", "lang_en")) }
        assertTrue(failure.isFailure)
        assertTrue(server.requested.none { it.endsWith(".dat") })
    }

    @Test
    fun `a patch that ships nothing loadable is reported, not installed`() {
        val root = gameWith("KOUMAKYO_TL.dat")
        val server = StubServer(
            mapOf("thpatch/lang_en/patch.js" to """{"id":"lang_en","games":["th06"],"files":["readme.txt"]}""")
        )
        val installer = TranslationInstaller(root, languages(root), open = server::open)

        val failure = runCatching { installer.install("th06", installer.patch("thpatch", "lang_en")) }
        assertTrue(failure.exceptionOrNull()!!.message!!.contains("no files"))
    }

    @Test
    fun `unreadable manifests are not offered`() {
        val root = gameWith("KOUMAKYO_TL.dat")
        val server = StubServer(
            mapOf(
                "thpatch/lang_en/patch.js" to manifest,
                "base_tsa/patch.js" to "<html>not a manifest</html>"
            )
        )
        val installer = TranslationInstaller(root, languages(root), open = server::open)

        val offers = installer.offersFor("th06")
        assertEquals(listOf("lang_en"), offers.map { it.patchId })
    }

    @Test
    fun `installs live srv thpatch net lang_en overlay files for th07 and converts musiccmt`() {
        val root = temporary.newFolder("games_th07").also { File(it, "th07").mkdirs() }
        val server = StubServer(
            mapOf(
                "lang_en/patch.js" to """{"id":"lang_en","title":"English language pack"}""",
                "lang_en/files.js" to """{"th07/th07logo.jpg":3408355045,"th07/musiccmt.js":3539832143,"th06/title02.png":111,"th07/removed.png":null}""",
                "lang_en/th07/th07logo.jpg" to "translated-logo-bytes",
                "lang_en/th07/musiccmt.js" to """{"1":["@","Title theme"],"2":["@","Stage 1"]}"""
            )
        )
        val installer = TranslationInstaller(root, languages(root), open = server::open)

        val offers = installer.offersFor("th07")
        assertEquals(1, offers.size)
        assertEquals("", offers.first().repository)
        assertEquals("lang_en", offers.first().patchId)

        val patch = installer.patch(offers.first().repository, offers.first().patchId)
        val outcome = installer.install("th07", patch)

        assertTrue("th07logo.jpg" in outcome.installed)
        assertTrue("musiccmt.js" in outcome.installed)
        assertEquals("translated-logo-bytes", File(languages(root), "th07/th07logo.jpg").readText())
        assertTrue(File(languages(root), "th07/.installed").isFile)
        // musiccmt.js is converted to musiccmt.txt when org.json is active (real runtime).
        assertFalse(File(languages(root), "th07/title02.png").exists())
    }

    @Test
    fun `installs live srv thpatch net lang_en overlay files for th10 th11 and th12`() {
        val root = temporary.newFolder("games_th10_12").also {
            File(it, "th10").mkdirs()
            File(it, "th11").mkdirs()
            File(it, "th12").mkdirs()
        }
        val server = StubServer(
            mapOf(
                "lang_en/patch.js" to """{"id":"lang_en","title":"English language pack"}""",
                "lang_en/files.js" to """{"th10/st01a.msg":1309257010,"th11/st01a.msg":2191764908,"th12/st01a.msg":204253775,"th12/e00.end":1683670609}""",
                "lang_en/th10/st01a.msg" to "th10-en-msg",
                "lang_en/th11/st01a.msg" to "th11-en-msg",
                "lang_en/th12/st01a.msg" to "th12-en-msg",
                "lang_en/th12/e00.end" to "th12-en-end"
            )
        )
        val installer = TranslationInstaller(root, languages(root), open = server::open)

        for (gameId in listOf("th10", "th11", "th12")) {
            val offer = installer.offersFor(gameId).first()
            val patch = installer.patch(offer.repository, offer.patchId)
            val outcome = installer.install(gameId, patch)
            assertTrue("st01a.msg" in outcome.installed)
            assertEquals("$gameId-en-msg", File(languages(root), "$gameId/st01a.msg").readText())
            assertTrue(File(languages(root), "$gameId/.installed").isFile)
        }
        assertEquals("th12-en-end", File(languages(root), "th12/e00.end").readText())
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

    @Test
    fun `declared dependencies are installed with the patch that needs them`() {
        // lang_en diffs against nmlgc/base_tsa's shared assets; installing
        // only the language folder used to leave the game half-translated.
        val root = gameWith("KOUMAKYO_TL.dat")
        val server = StubServer(
            mapOf(
                "lang_en/patch.js" to """{"id":"lang_en","games":["th06"],"dependencies":["nmlgc/base_tsa"],"files":["KOUMAKYO_TL.dat"]}""",
                "lang_en/KOUMAKYO_TL.dat" to "translated-tl",
                // Flat server layout: nmlgc/base_tsa lives at /base_tsa/.
                "base_tsa/patch.js" to """{"id":"base_tsa"}""",
                "base_tsa/files.js" to """{"th06/title02.png":3505866099}""",
                "base_tsa/th06/title02.png" to "base-title"
            )
        )
        val installer = TranslationInstaller(root, languages(root), open = server::open)

        val outcome = installer.install("th06", installer.patch("", "lang_en"))

        assertEquals(listOf("KOUMAKYO_TL.dat", "title02.png"), outcome.installed)
        assertEquals(listOf("lang_en", "base_tsa"), outcome.patchIds)
        assertEquals("translated-tl", File(languages(root), "th06/KOUMAKYO_TL.dat").readText())
        assertEquals("base-title", File(languages(root), "th06/title02.png").readText())
        val marker = File(languages(root), "th06/.installed").readText()
        assertTrue("deps=base_tsa" in marker)
        // Resolution went flat first; the namespaced path was never asked for.
        assertTrue(server.requested.none { "/nmlgc/" in it })
    }

    @Test
    fun `a missing dependency aborts the install without touching the game`() {
        val root = gameWith("KOUMAKYO_TL.dat")
        val server = StubServer(
            mapOf(
                "lang_en/patch.js" to """{"id":"lang_en","games":["th06"],"dependencies":["nmlgc/base_tsa"],"files":["KOUMAKYO_TL.dat"]}""",
                "lang_en/KOUMAKYO_TL.dat" to "translated-tl"
                // nmlgc/base_tsa/patch.js deliberately absent (404).
            )
        )
        val installer = TranslationInstaller(root, languages(root), open = server::open)

        val failure = runCatching { installer.install("th06", installer.patch("", "lang_en")) }

        assertTrue(failure.isFailure)
        assertEquals("original", File(root, "th06/KOUMAKYO_TL.dat").readText())
        assertFalse(File(languages(root), "th06/.installed").exists())
        assertFalse(File(languages(root), "th06/.lang-staging").exists())
    }

    @Test
    fun `a truncated download is refused instead of stored as complete`() {
        // The server declares 999 bytes but the connection ends after 5:
        // HTTP reports a clean EOF, so only the Content-Length check can
        // tell an interrupted transfer from a complete file.
        val root = gameWith("KOUMAKYO_TL.dat")
        val server = StubServer(
            bodies = mapOf(
                "lang_en/patch.js" to """{"id":"lang_en","games":["th06"],"files":["KOUMAKYO_TL.dat"]}""",
                "lang_en/KOUMAKYO_TL.dat" to "short"
            ),
            declaredLengths = mapOf("lang_en/KOUMAKYO_TL.dat" to 999L)
        )
        val installer = TranslationInstaller(root, languages(root), open = server::open)

        val failure = runCatching { installer.install("th06", installer.patch("", "lang_en")) }

        assertTrue(failure.isFailure)
        assertTrue(failure.exceptionOrNull()!!.message!!.contains("truncated"))
        assertEquals("original", File(root, "th06/KOUMAKYO_TL.dat").readText())
        assertFalse(File(languages(root), "th06/.lang-staging").exists())
    }

    @Test
    fun `an empty download body is refused`() {
        val root = gameWith("KOUMAKYO_TL.dat")
        val server = StubServer(
            mapOf(
                "lang_en/patch.js" to """{"id":"lang_en","games":["th06"],"files":["KOUMAKYO_TL.dat"]}""",
                "lang_en/KOUMAKYO_TL.dat" to ""
            )
        )
        val installer = TranslationInstaller(root, languages(root), open = server::open)

        val failure = runCatching { installer.install("th06", installer.patch("", "lang_en")) }

        assertTrue(failure.isFailure)
        assertEquals("original", File(root, "th06/KOUMAKYO_TL.dat").readText())
    }

    @Test
    fun `a failure halfway leaves the previous install exactly as it was`() {
        // The old flow wrote file-by-file into the live overlay, so a
        // failure on file 2 left file 1 (new language) mixed into the old
        // patch under the old marker. Staging must keep both generations
        // apart: previous overlay and marker untouched, staging gone.
        val root = temporary.newFolder("games_th07_partial").also { File(it, "th07").mkdirs() }
        val overlay = File(languages(root), "th07").also { it.mkdirs() }
        File(overlay, "th07logo.jpg").writeText("previous-logo")
        File(overlay, ".installed").writeText("patch=lang_en\nfiles=1\n")
        val server = StubServer(
            mapOf(
                "lang_en/patch.js" to """{"id":"lang_en"}""",
                "lang_en/files.js" to """{"th07/th07logo.jpg":2473696609,"th07/missing.png":2}""",
                "lang_en/th07/th07logo.jpg" to "new-logo"
                // th07/missing.png deliberately absent (404 mid-install).
            )
        )
        val installer = TranslationInstaller(root, languages(root), open = server::open)

        val failure = runCatching { installer.install("th07", installer.patch("", "lang_en")) }

        assertTrue(failure.isFailure)
        assertEquals("previous-logo", File(overlay, "th07logo.jpg").readText())
        assertEquals("patch=lang_en\nfiles=1\n", File(overlay, ".installed").readText())
        assertFalse(File(languages(root), "th07/.lang-staging").exists())
        assertFalse(File(languages(root), "th07/.thpatch-old").exists())
    }

    @Test
    fun `jdiff and script entries are skipped and counted not installed`() {
        // .jdiff dialogue diffs and thcrap .js scripts need thcrap's hook
        // engine; writing them verbatim changed nothing on screen while
        // reporting a complete install. They are skipped and counted.
        val root = temporary.newFolder("games_th07_kinds").also { File(it, "th07").mkdirs() }
        val server = StubServer(
            mapOf(
                "lang_en/patch.js" to """{"id":"lang_en"}""",
                "lang_en/files.js" to """{"th07/th07logo.jpg":3834550803,"th07/st01.msg.jdiff":2,"th07/spells.js":3,"th07/musiccmt.js":1820827198}""",
                "lang_en/th07/th07logo.jpg" to "logo",
                "lang_en/th07/st01.msg.jdiff" to "{}",
                "lang_en/th07/spells.js" to "// script",
                "lang_en/th07/musiccmt.js" to """{"1":["@","Title"]}"""
            )
        )
        val installer = TranslationInstaller(root, languages(root), open = server::open)

        val outcome = installer.install("th07", installer.patch("", "lang_en"))

        assertEquals(listOf("th07logo.jpg", "musiccmt.js"), outcome.installed)
        assertEquals(2, outcome.skippedUnsupported)
        assertFalse(File(languages(root), "th07/st01.msg.jdiff").exists())
        assertFalse(File(languages(root), "th07/spells.js").exists())
        // The skipped entries were never even downloaded.
        assertTrue(server.requested.none { it.endsWith(".jdiff") || it.endsWith("spells.js") })
        val marker = File(languages(root), "th07/.installed").readText()
        assertTrue("skipped=2" in marker)
    }

    @Test
    fun `progress totals come from the declared content length`() {
        val root = temporary.newFolder("games_th07_progress").also { File(it, "th07").mkdirs() }
        val server = StubServer(
            mapOf(
                "lang_en/patch.js" to """{"id":"lang_en"}""",
                "lang_en/files.js" to """{"th07/th07logo.jpg":3235050856}""",
                "lang_en/th07/th07logo.jpg" to "logo-bytes"
            )
        )
        val installer = TranslationInstaller(root, languages(root), open = server::open)
        val totals = mutableListOf<Long>()
        val transferredSeen = mutableListOf<Long>()

        installer.install("th07", installer.patch("", "lang_en")) { _, transferred, total ->
            transferredSeen += transferred
            totals += total
        }

        // Previously every total was -1 (unknown): the UI progress bar never moved.
        assertTrue(totals.isNotEmpty())
        assertEquals(10L, totals.last())
        assertEquals(10L, transferredSeen.last())
    }

    @Test
    fun `offers fail loudly when no manifest can be read at all`() {
        // Offline used to look exactly like "no patch for this game".
        val installer = TranslationInstaller(
            temporary.newFolder("games_offline"),
            File("unused-languages"),
            open = { throw IOException("offline") }
        )

        val failure = runCatching { installer.offersFor("th06") }

        assertTrue(failure.isFailure)
        assertTrue(failure.exceptionOrNull()!!.message!!.contains("Could not read any patch manifest"))
    }

    private fun crc32Of(text: String): Long {
        val crc = java.util.zip.CRC32()
        crc.update(text.toByteArray())
        return crc.value
    }

    @Test
    fun `a checksum mismatch is retried then refuses the whole install`() {
        // files.js publishes the CRC32 of the good body; the server keeps
        // serving different bytes of the same length. Length alone used to
        // accept this as a complete file. Now: retry, then fail loud, with
        // the previous install and its marker untouched.
        val root = temporary.newFolder("games_th07_crc").also { File(it, "th07").mkdirs() }
        val overlay = File(languages(root), "th07").also { it.mkdirs() }
        File(overlay, "th07logo.jpg").writeText("previous-logo")
        File(overlay, ".installed").writeText("patch=lang_en\nfiles=1\n")
        val server = StubServer(
            mapOf(
                "lang_en/patch.js" to """{"id":"lang_en"}""",
                "lang_en/files.js" to """{"th07/th07logo.jpg":[11,${crc32Of("good-bytes!")}]}""",
                "lang_en/th07/th07logo.jpg" to "bad-bytes!!"
            )
        )
        val installer = TranslationInstaller(root, languages(root), open = server::open, retryDelayMs = 0)

        val failure = runCatching { installer.install("th07", installer.patch("", "lang_en")) }

        assertTrue(failure.isFailure)
        assertTrue(failure.exceptionOrNull()!!.message!!.contains("Checksum mismatch"))
        assertEquals("previous-logo", File(overlay, "th07logo.jpg").readText())
        assertEquals("patch=lang_en\nfiles=1\n", File(overlay, ".installed").readText())
        assertFalse(File(languages(root), "th07/.lang-staging").exists())
        assertEquals(
            TranslationInstaller.MAX_DOWNLOAD_ATTEMPTS,
            server.requested.count { it.endsWith("th07logo.jpg") }
        )
    }

    @Test
    fun `a recoverable network failure is retried and the install succeeds`() {
        val root = temporary.newFolder("games_th07_retry").also { File(it, "th07").mkdirs() }
        val server = StubServer(
            mapOf(
                "lang_en/patch.js" to """{"id":"lang_en"}""",
                "lang_en/files.js" to """{"th07/th07logo.jpg":[4,${crc32Of("logo")}]}""",
                "lang_en/th07/th07logo.jpg" to "logo"
            )
        )
        var assetAttempts = 0
        val flaky: (String) -> TranslationInstaller.Fetched = { url ->
            if (url.endsWith("th07logo.jpg") && ++assetAttempts == 1) {
                throw IOException("HTTP 500 for $url")
            }
            server.open(url)
        }
        val installer = TranslationInstaller(root, languages(root), open = flaky, retryDelayMs = 0)

        val outcome = installer.install("th07", installer.patch("", "lang_en"))

        assertEquals(listOf("th07logo.jpg"), outcome.installed)
        assertEquals(2, assetAttempts)
        assertEquals("logo", File(languages(root), "th07/th07logo.jpg").readText())
        assertTrue(File(languages(root), "th07/.installed").isFile)
    }

    @Test
    fun `progress aggregates the published sizes across all files`() {
        val root = temporary.newFolder("games_th07_agg").also { File(it, "th07").mkdirs() }
        val server = StubServer(
            mapOf(
                "lang_en/patch.js" to """{"id":"lang_en"}""",
                "lang_en/files.js" to """{"th07/a.png":[4,${crc32Of("aaaa")}],"th07/b.png":[6,${crc32Of("bbbbbb")}]}""",
                "lang_en/th07/a.png" to "aaaa",
                "lang_en/th07/b.png" to "bbbbbb"
            )
        )
        val installer = TranslationInstaller(root, languages(root), open = server::open, retryDelayMs = 0)
        val totals = mutableListOf<Long>()
        val transferredSeen = mutableListOf<Long>()

        installer.install("th07", installer.patch("", "lang_en")) { _, transferred, total ->
            transferredSeen += transferred
            totals += total
        }

        // The bar now sweeps 0 -> 10 across BOTH files instead of restarting
        // per file (or sitting at unknown because sizes were discarded).
        assertEquals(10L, totals.last())
        assertEquals(10L, transferredSeen.last())
        assertTrue(totals.all { it == 10L })
    }

}
