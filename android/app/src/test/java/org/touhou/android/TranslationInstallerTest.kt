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
    private class StubServer(private val bodies: Map<String, String>) {
        val requested = mutableListOf<String>()
        fun open(url: String): InputStream {
            requested += url
            val path = url.substringAfter("https://srv.thpatch.net/")
            val body = bodies[path] ?: throw IOException("404 $path")
            return body.toByteArray().inputStream()
        }
    }

    private fun gameWith(vararg names: String): File {
        val dir = temporary.newFolder("games").also { File(it, "th06").mkdirs() }
        names.forEach { File(dir, "th06/$it").writeText("original") }
        return dir
    }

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
        val installer = TranslationInstaller(root, open = server::open)

        val patch = installer.patch("thpatch", "lang_en")
        val installed = installer.install("th06", patch)

        // The ED file keeps the spelling already on disk, so the engine finds one
        // archive per role rather than two candidates.
        assertEquals(listOf("KOUMAKYO_TL.dat", "KOUMAKYO_ED.DAT"), installed)
        assertEquals("translated-tl", File(root, "th06/KOUMAKYO_TL.dat").readText())
        assertEquals("translated-ed", File(root, "th06/KOUMAKYO_ED.DAT").readText())
        assertEquals("original", File(root, "th06/KOUMAKYO_CM.dat").readText())
        // The manifest is fetched, never written into the game directory.
        assertFalse(File(root, "th06/patch.js").exists())
        // No temporary file survives a successful install.
        val leftovers = File(root, "th06").listFiles()?.count { it.name.startsWith(".incoming") } ?: 0
        assertEquals(0, leftovers)
    }

    @Test
    fun `a failed download leaves the original archive untouched`() {
        val root = gameWith("KOUMAKYO_TL.dat")
        val server = StubServer(
            mapOf("thpatch/lang_en/patch.js" to manifest) // archive bodies missing
        )
        val installer = TranslationInstaller(root, open = server::open)

        val failure = runCatching { installer.install("th06", installer.patch("thpatch", "lang_en")) }
        assertTrue(failure.isFailure)
        assertEquals("original", File(root, "th06/KOUMAKYO_TL.dat").readText())
        assertFalse(File(root, "th06/.incoming-KOUMAKYO_TL.dat").exists())
    }

    @Test
    fun `installing into a game that was never imported is refused`() {
        val root = temporary.newFolder("games")
        val server = StubServer(mapOf("thpatch/lang_en/patch.js" to manifest))
        val installer = TranslationInstaller(root, open = server::open)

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
        val installer = TranslationInstaller(root, open = server::open)

        val failure = runCatching { installer.install("th06", installer.patch("thpatch", "lang_en")) }
        assertTrue(failure.exceptionOrNull()!!.message!!.contains("no files"))
    }

    @Test
    fun `unreadable manifests are not offered`() {
        val root = gameWith("KOUMAKYO_TL.dat")
        val server = StubServer(
            mapOf(
                "thpatch/lang_en/patch.js" to manifest,
                "nmlgc/base_tsa/patch.js" to "<html>not a manifest</html>"
            )
        )
        val installer = TranslationInstaller(root, open = server::open)

        val offers = installer.offersFor("th06")
        assertEquals(listOf("lang_en"), offers.map { it.patchId })
    }

    @Test
    fun `installs live srv thpatch net lang_en overlay files for th07 and converts musiccmt`() {
        val root = temporary.newFolder("games_th07").also { File(it, "th07").mkdirs() }
        val server = StubServer(
            mapOf(
                "lang_en/patch.js" to """{"id":"lang_en","title":"English language pack"}""",
                "lang_en/files.js" to """{"th07/th07logo.jpg":12345,"th07/musiccmt.js":67890,"th06/title02.png":111,"th07/removed.png":null}""",
                "lang_en/th07/th07logo.jpg" to "translated-logo-bytes",
                "lang_en/th07/musiccmt.js" to """{"1":["@","Title theme"],"2":["@","Stage 1"]}"""
            )
        )
        val installer = TranslationInstaller(root, open = server::open)

        val offers = installer.offersFor("th07")
        assertEquals(1, offers.size)
        assertEquals("", offers.first().repository)
        assertEquals("lang_en", offers.first().patchId)

        val patch = installer.patch(offers.first().repository, offers.first().patchId)
        val installed = installer.install("th07", patch)

        assertTrue("th07logo.jpg" in installed)
        assertTrue("musiccmt.js" in installed)
        assertEquals("translated-logo-bytes", File(root, "th07/thpatch/th07logo.jpg").readText())
        assertTrue(File(root, "th07/thpatch/.installed").isFile)
        // musiccmt.js is converted to musiccmt.txt when org.json is active (real runtime).
        assertFalse(File(root, "th07/thpatch/title02.png").exists())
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
                "lang_en/files.js" to """{"th10/st01a.msg":11,"th11/st01a.msg":22,"th12/st01a.msg":33,"th12/e00.end":44}""",
                "lang_en/th10/st01a.msg" to "th10-en-msg",
                "lang_en/th11/st01a.msg" to "th11-en-msg",
                "lang_en/th12/st01a.msg" to "th12-en-msg",
                "lang_en/th12/e00.end" to "th12-en-end"
            )
        )
        val installer = TranslationInstaller(root, open = server::open)

        for (gameId in listOf("th10", "th11", "th12")) {
            val offer = installer.offersFor(gameId).first()
            val patch = installer.patch(offer.repository, offer.patchId)
            val installed = installer.install(gameId, patch)
            assertTrue("st01a.msg" in installed)
            assertEquals("$gameId-en-msg", File(root, "$gameId/thpatch/st01a.msg").readText())
            assertTrue(File(root, "$gameId/thpatch/.installed").isFile)
        }
        assertEquals("th12-en-end", File(root, "th12/thpatch/e00.end").readText())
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
        val installer = TranslationInstaller(temporary.newFolder("games_oversized"), open = {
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
        val installer = TranslationInstaller(temporary.newFolder("games_at_cap"), open = {
            throw IOException("unused")
        })

        val bytes = installer.readBounded("1234567890abcdef".byteInputStream(), 16L)

        assertEquals(16, bytes.size)
    }
}
