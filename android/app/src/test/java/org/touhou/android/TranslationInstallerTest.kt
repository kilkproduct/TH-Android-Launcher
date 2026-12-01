package org.touhou.android

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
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
          "files": ["紅魔郷TL.dat", "KOUMAKYO_ED.dat"]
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

    @Test
    fun `installs patch archives over the files the engine opens`() {
        val root = gameWith("紅魔郷TL.dat", "紅魔郷ED.dat", "紅魔郷CM.dat")
        val server = StubServer(
            mapOf(
                "thpatch/lang_en/patch.js" to manifest,
                "thpatch/lang_en/紅魔郷TL.dat" to "translated-tl",
                "thpatch/lang_en/KOUMAKYO_ED.dat" to "translated-ed"
            )
        )
        val installer = TranslationInstaller(root, open = server::open)

        val patch = installer.patch("thpatch", "lang_en")
        val installed = installer.install("th06", patch)

        assertEquals(listOf("紅魔郷TL.dat", "紅魔郷ED.dat"), installed)
        assertEquals("translated-tl", File(root, "th06/紅魔郷TL.dat").readText())
        assertEquals("translated-ed", File(root, "th06/紅魔郷ED.dat").readText())
        assertEquals("original", File(root, "th06/紅魔郷CM.dat").readText())
        // The manifest is fetched, never written into the game directory.
        assertFalse(File(root, "th06/patch.js").exists())
        assertNull(root.listFiles()?.firstOrNull { it.name.startsWith(".incoming") })
    }

    @Test
    fun `a failed download leaves the original archive untouched`() {
        val root = gameWith("紅魔郷TL.dat")
        val server = StubServer(
            mapOf("thpatch/lang_en/patch.js" to manifest) // archive bodies missing
        )
        val installer = TranslationInstaller(root, open = server::open)

        val failure = runCatching { installer.install("th06", installer.patch("thpatch", "lang_en")) }
        assertTrue(failure.isFailure)
        assertEquals("original", File(root, "th06/紅魔郷TL.dat").readText())
        assertFalse(File(root, "th06/.incoming-紅魔郷TL.dat").exists())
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
        val root = gameWith("紅魔郷TL.dat")
        val server = StubServer(
            mapOf("thpatch/lang_en/patch.js" to """{"id":"lang_en","games":["th06"],"files":["readme.txt"]}""")
        )
        val installer = TranslationInstaller(root, open = server::open)

        val failure = runCatching { installer.install("th06", installer.patch("thpatch", "lang_en")) }
        assertTrue(failure.exceptionOrNull()!!.message!!.contains("no files"))
    }

    @Test
    fun `unreadable manifests are not offered`() {
        val root = gameWith("紅魔郷TL.dat")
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
}
