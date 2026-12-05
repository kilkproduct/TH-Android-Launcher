package org.touhou.android

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * The app-level font copy is what makes a font installed before the game reach the
 * game afterwards. Its rules are plain file operations, so they are checked here
 * rather than trusted.
 */
class FontStoreTest {

    @get:Rule
    val temporaryFolder = TemporaryFolder()

    private val filesDir: File get() = temporaryFolder.root

    private fun installAppFont(bytes: Int = 64, fill: Byte = 1): File {
        val folder = File(filesDir, "font")
        folder.mkdirs()
        return File(folder, FontStore.FILE_NAME).apply { writeBytes(ByteArray(bytes) { fill }) }
    }

    private fun gameDirectory(gameId: String): File =
        File(File(filesDir, "games"), gameId).apply { mkdirs() }

    @Test
    fun `nothing is installed until a font is written`() {
        assertFalse(FontStore.isInstalled(filesDir))
        installAppFont()
        assertTrue(FontStore.isInstalled(filesDir))
    }

    @Test
    fun `an empty font is not treated as installed`() {
        // A zero-byte copy would fail at launch exactly like a missing one, so it
        // must not let the first-launch screen skip the step.
        val folder = File(filesDir, "font").apply { mkdirs() }
        File(folder, FontStore.FILE_NAME).writeBytes(ByteArray(0))
        assertFalse(FontStore.isInstalled(filesDir))
    }

    @Test
    fun `the font reaches a title that already has game data`() {
        gameDirectory("th06")
        installAppFont()
        assertTrue(FontStore.installInto("th06", filesDir))
        val copied = File(gameDirectory("th06"), FontStore.FILE_NAME)
        assertTrue(copied.isFile)
        assertEquals(64L, copied.length())
    }

    @Test
    fun `th06 also gets the name its own fallback looks for`() {
        // TH06 tries msgothic.ttc and then NotoSansJP-Regular.ttf. A font present
        // only under the first name is not drawn unless real MS Gothic is there,
        // so both are written for that title.
        gameDirectory("th06")
        installAppFont()
        assertTrue(FontStore.installInto("th06", filesDir))
        val fallback = File(gameDirectory("th06"), BundledFont.TH06_NAME)
        assertTrue(fallback.isFile)
        assertEquals(64L, fallback.length())
    }

    @Test
    fun `a title without game data is left alone`() {
        // Creating the directory early would make an empty folder look like an
        // installed game.
        installAppFont()
        assertFalse(FontStore.installInto("th06", filesDir))
        assertFalse(File(File(filesDir, "games"), "th06").exists())
    }

    @Test
    fun `installing with no font stored is a no-op`() {
        gameDirectory("th07")
        assertFalse(FontStore.installInto("th07", filesDir))
        assertFalse(File(gameDirectory("th07"), FontStore.FILE_NAME).exists())
    }

    @Test
    fun `the copy is refreshed when the stored font changes`() {
        gameDirectory("th06")
        installAppFont(bytes = 64, fill = 1)
        FontStore.installInto("th06", filesDir)
        // A different font replaces the old one rather than leaving the title on
        // the copy that was there first.
        installAppFont(bytes = 128, fill = 2)
        assertTrue(FontStore.installInto("th06", filesDir))
        assertEquals(128L, File(gameDirectory("th06"), FontStore.FILE_NAME).length())
    }

    @Test
    fun `a font the player chose is never overwritten by the bundled one`() {
        // Any non-empty file wins, however small. A size threshold used to decide
        // this, which would overwrite a subsetted font the player picked on purpose.
        val chosen = File(filesDir, "chosen.ttf").apply { writeBytes(ByteArray(200) { 7 }) }
        assertTrue(BundledFont.isUsable(chosen))
    }

    @Test
    fun `an absent or empty font is replaced by the bundled one`() {
        assertFalse(BundledFont.isUsable(File(filesDir, "missing.ttf")))
        assertFalse(BundledFont.isUsable(File(filesDir, "empty.ttf").apply { writeBytes(ByteArray(0)) }))
    }

    @Test
    fun `every installed title receives it`() {
        gameDirectory("th06")
        gameDirectory("th07")
        installAppFont()
        assertEquals(listOf("th06", "th07"), FontStore.installIntoAll(filesDir))
    }

    @Test
    fun `th08 also receives the app font when installed`() {
        gameDirectory("th06")
        gameDirectory("th07")
        gameDirectory("th08")
        installAppFont()
        assertEquals(listOf("th06", "th07", "th08"), FontStore.installIntoAll(filesDir))
        assertEquals(64L, File(gameDirectory("th08"), FontStore.FILE_NAME).length())
    }

    @Test
    fun `th09 also receives the app font when installed`() {
        gameDirectory("th06")
        gameDirectory("th07")
        gameDirectory("th08")
        gameDirectory("th09")
        installAppFont()
        assertEquals(listOf("th06", "th07", "th08", "th09"), FontStore.installIntoAll(filesDir))
        assertEquals(64L, File(gameDirectory("th09"), FontStore.FILE_NAME).length())
    }

    @Test
    fun `th10 also receives the app font when installed`() {
        gameDirectory("th06")
        gameDirectory("th07")
        gameDirectory("th08")
        gameDirectory("th09")
        gameDirectory("th10")
        installAppFont()
        assertEquals(listOf("th06", "th07", "th08", "th09", "th10"), FontStore.installIntoAll(filesDir))
        assertEquals(64L, File(gameDirectory("th10"), FontStore.FILE_NAME).length())
    }

    @Test
    fun `th11 also receives the app font when installed`() {
        gameDirectory("th06")
        gameDirectory("th07")
        gameDirectory("th08")
        gameDirectory("th09")
        gameDirectory("th10")
        gameDirectory("th11")
        installAppFont()
        assertEquals(listOf("th06", "th07", "th08", "th09", "th10", "th11"), FontStore.installIntoAll(filesDir))
        assertEquals(64L, File(gameDirectory("th11"), FontStore.FILE_NAME).length())
    }
}
