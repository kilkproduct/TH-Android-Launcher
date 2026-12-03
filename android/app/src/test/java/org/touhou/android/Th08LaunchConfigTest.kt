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
 * Tests for the TH08 `last_error.txt` crash/failure reporting contract.
 */
class Th08LaunchConfigTest {

    @get:Rule
    val temp = TemporaryFolder()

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
