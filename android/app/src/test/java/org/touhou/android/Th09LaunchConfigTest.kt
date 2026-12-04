package org.touhou.android

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class Th09LaunchConfigTest {

    @get:Rule
    val tempDir = TemporaryFolder()

    @Test
    fun `consumes and removes last_error txt written by isolated th09 process`() {
        val saveDir = tempDir.newFolder("saves-th09")
        assertNull(Th09LaunchConfig.consumeLastError(saveDir))

        val errorFile = File(saveDir, Th09LaunchConfig.LAST_ERROR_FILE)
        errorFile.writeText("\nMissing TH09 data archive\nsecond detail line\n")

        val consumed = Th09LaunchConfig.consumeLastError(saveDir)
        assertEquals("Missing TH09 data archive\nsecond detail line", consumed)
        assertFalse(errorFile.exists())
        assertEquals("Missing TH09 data archive", Th09LaunchConfig.headline(consumed!!))
    }
}
