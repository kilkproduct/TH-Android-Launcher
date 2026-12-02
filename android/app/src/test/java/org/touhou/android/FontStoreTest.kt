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
    fun `every installed title receives it`() {
        gameDirectory("th06")
        gameDirectory("th07")
        installAppFont()
        assertEquals(listOf("th06", "th07"), FontStore.installIntoAll(filesDir))
    }
}
