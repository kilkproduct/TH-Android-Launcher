package org.touhou.android

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class Th07InstalledFilesTest {
    private val required = listOf("th07.dat", "thbgm.dat", "msgothic.ttc")

    @Test fun acceptsTheCompleteNonEmptyRequiredSet() {
        val files = mapOf(
            "th07.dat" to 1024L,
            "thbgm.dat" to 4096L,
            "msgothic.ttc" to 512L
        )
        assertEquals(required, Th07ImportRules.satisfiedRequiredFiles(files.keys, files::get))
    }

    @Test fun rejectsAZeroByteRequiredFile() {
        val files = mapOf(
            "th07.dat" to 0L,
            "thbgm.dat" to 4096L,
            "msgothic.ttc" to 512L
        )
        assertEquals(null, Th07ImportRules.satisfiedRequiredFiles(files.keys, files::get))
    }

    @Test fun rejectsAnIncompleteSet() {
        val files = mapOf("th07.dat" to 1024L, "thbgm.dat" to 4096L)
        assertEquals(null, Th07ImportRules.satisfiedRequiredFiles(files.keys, files::get))
    }

    @Test fun reportsWhetherLaunchDataIsPresent() {
        assertTrue(Th07ImportRules.launchDataPresent(mapOf("th07.dat" to 1024L, "thbgm.dat" to 4096L, "msgothic.ttc" to 8L).keys) { name ->
            when (name) {
                "th07.dat" -> 1024L
                "thbgm.dat" -> 4096L
                else -> 8L
            }
        })
        assertFalse(Th07ImportRules.launchDataPresent(mapOf("th07.dat" to 0L).keys) { 0L })
    }
}
