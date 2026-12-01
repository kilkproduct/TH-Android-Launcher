package org.touhou.android

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class Th07InstalledFilesTest {
    /** What the engine needs to start: the game archive and the font. */
    private val required = listOf("th07.dat", "msgothic.ttc")

    @Test fun acceptsTheCompleteNonEmptyRequiredSet() {
        val files = mapOf("th07.dat" to 1024L, "msgothic.ttc" to 512L)
        assertEquals(required, Th07ImportRules.satisfiedRequiredFiles(files.keys, files::get))
    }

    @Test fun rejectsAZeroByteRequiredFile() {
        val files = mapOf("th07.dat" to 0L, "msgothic.ttc" to 512L)
        assertEquals(null, Th07ImportRules.satisfiedRequiredFiles(files.keys, files::get))
    }

    @Test fun rejectsAnIncompleteSet() {
        val files = mapOf("th07.dat" to 1024L)
        assertEquals(null, Th07ImportRules.satisfiedRequiredFiles(files.keys, files::get))
    }

    @Test fun musicIsOptionalBecauseThePickerAsksForItSeparately() {
        // The game starts and runs silently without thbgm.dat; requiring it made
        // Play unreachable until a player found a file in another folder.
        val files = mapOf("th07.dat" to 1024L, "msgothic.ttc" to 512L)
        assertTrue(Th07ImportRules.launchDataPresent(files.keys, files::get))
        assertFalse(Th07ImportRules.requiredFiles.contains("thbgm.dat"))
    }

    @Test fun reportsWhetherLaunchDataIsPresent() {
        val complete = mapOf("th07.dat" to 1024L, "msgothic.ttc" to 8L, "thbgm.dat" to 4096L)
        assertTrue(Th07ImportRules.launchDataPresent(complete.keys) { complete[it] })
        assertFalse(Th07ImportRules.launchDataPresent(mapOf("th07.dat" to 0L).keys) { 0L })
    }
}
