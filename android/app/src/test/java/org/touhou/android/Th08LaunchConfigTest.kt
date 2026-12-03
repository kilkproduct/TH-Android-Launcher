package org.touhou.android

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * Tests for the TH08 launcher-to-engine `launch.cfg` handoff and `last_error.txt`
 * crash/failure reporting contract.
 */
class Th08LaunchConfigTest {

    @get:Rule
    val temp = TemporaryFolder()

    @Test
    fun `disables reference touch overlay and unfocused port menu with optional font`() {
        val withoutFont = Th08LaunchConfig.render(fontFile = null)
        assertEquals("touch_mode = off\npause_unfocused = off\n", withoutFont)

        val font = temp.newFile("msgothic.ttc").apply { writeBytes(ByteArray(16) { 1 }) }
        val withFont = Th08LaunchConfig.render(fontFile = font)
        assertTrue(withFont.contains("touch_mode = off"))
        assertTrue(withFont.contains("pause_unfocused = off"))
        assertTrue(withFont.contains("font = ${font.absolutePath}"))
    }

    @Test
    fun `writes launch cfg atomically into save directory`() {
        val saveDir = File(temp.root, "saves/th08")
        assertTrue(Th08LaunchConfig.write(saveDir, fontFile = null))
        val written = File(saveDir, Th08LaunchConfig.LAUNCH_CFG_NAME)
        assertTrue(written.isFile)
        assertEquals("touch_mode = off\npause_unfocused = off\n", written.readText())
    }

    @Test
    fun `consumes and clears last_error txt cleanly`() {
        val saveDir = temp.newFolder("saves-th08")
        assertNull(Th08LaunchConfig.consumeLastError(saveDir))

        val errorFile = File(saveDir, Th08LaunchConfig.LAST_ERROR_NAME)
        errorFile.writeText("th08 0.2.1\nerror : missing th08.dat\n")
        val first = Th08LaunchConfig.consumeLastError(saveDir)
        assertTrue(first!!.contains("missing th08.dat"))
        assertFalse(errorFile.exists())
        assertNull(Th08LaunchConfig.consumeLastError(saveDir))
        assertEquals("error : missing th08.dat", Th08LaunchConfig.headline(first))
    }

    @Test
    fun `clearLastError deletes stale error record before launch`() {
        val saveDir = temp.newFolder("saves-th08-clear")
        val errorFile = File(saveDir, Th08LaunchConfig.LAST_ERROR_NAME).apply { writeText("old crash") }
        Th08LaunchConfig.clearLastError(saveDir)
        assertFalse(errorFile.exists())
    }
}
