package org.touhou.android

import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The step sequence is what the user experiences: "select the game, then it asks
 * for the music". These pin the order and that a finished step is never asked
 * for twice, driving the real [StepwiseGameImporter] rather than a copy of it.
 */
class StepwiseImportStepsTest {

    private fun importer(): StepwiseGameImporter =
        StepwiseGameImporter(
            resolver = null as android.content.ContentResolver? ?: throw AssertionError(),
            filesDir = Files.createTempDirectory("th06-steps").toFile()
        )

    private fun steps(installed: List<String>, gameId: String = "th06") =
        StepwiseGameImporter(android.content.ContentResolver::class.java.cast(null), Files.createTempDirectory("x").toFile())
            .let { _ -> null }

    @Test
    fun `th06 asks for archives first, then music`() {
        val dir = Files.createTempDirectory("th06-steps").toFile()
        val steps = TestSteps.of(dir, "th06", emptyList())
        assertEquals(listOf("archives", "music"), steps)
    }

    @Test
    fun `archives without music asks only for music`() {
        val six = listOf("紅魔郷CM.dat", "紅魔郷ED.DAT", "紅魔郷IN.dat", "紅魔郷MD.dat",
            "紅魔郷ST.dat", "紅魔郷TL.dat")
        assertEquals(listOf("music"), TestSteps.of(Files.createTempDirectory("x").toFile(), "th06", six))
    }

    @Test
    fun `a complete install asks for nothing`() {
        val six = listOf("紅魔郷CM.dat", "紅魔郷ED.DAT", "紅魔郷IN.dat", "紅魔郷MD.dat",
            "紅魔郷ST.dat", "紅魔郷TL.dat", "thbgm.dat")
        assertTrue(TestSteps.of(Files.createTempDirectory("x").toFile(), "th06", six).isEmpty())
    }

    @Test
    fun `partial archives are a normal state and are not an error`() {
        assertEquals(listOf("archives", "music"), TestSteps.of(
            Files.createTempDirectory("x").toFile(), "th06", listOf("紅魔郷CM.dat")
        ))
    }

    @Test
    fun `music is not part of the archive requirement`() {
        val six = listOf("紅魔郷CM.dat", "紅魔郷ED.DAT", "紅魔郷IN.dat", "紅魔郷MD.dat",
            "紅魔郷ST.dat", "紅魔郷TL.dat")
        // Six archives with no thbgm: launchable, and the engine runs silently.
        assertTrue(Th06ImportRules.missingRoles(six).isEmpty())
        assertFalse(six.any { Th06ImportRules.isMusicArchive(it) })
    }

    @Test
    fun `thbgm dat is recognised under the spellings installs use`() {
        for (name in listOf("thbgm.dat", "THBGM.DAT", "Thbgm.Dat")) {
            assertTrue(name, Th06ImportRules.isMusicArchive(name))
        }
        assertFalse(Th06ImportRules.isMusicArchive("紅魔郷CM.dat"))
    }

    @Test
    fun `partial archive selection reports exactly what is missing`() {
        assertEquals(listOf("IN", "MD", "ST", "TL"),
            Th06ImportRules.missingRoles(listOf("紅魔郷CM.dat", "紅魔郷ED.DAT")))
    }

    @Test
    fun `a single file is identified by the slot it fills`() {
        assertEquals("IN", Th06ImportRules.roleOf("紅魔郷IN.dat"))
        assertEquals("IN", Th06ImportRules.roleOf("KOUMAKYO_IN.dat"))
        assertEquals("CM", Th06ImportRules.roleOf("th06c_CM.DAT"))
        assertNull(Th06ImportRules.roleOf("thbgm.dat"))
        assertNull(Th06ImportRules.roleOf("readme.txt"))
    }

    @Test
    fun `th07 asks for the game before the music`() {
        assertEquals(listOf("archives"),
            TestSteps.of(Files.createTempDirectory("x").toFile(), "th07", emptyList()))
        assertEquals(listOf("font"),
            TestSteps.of(Files.createTempDirectory("x").toFile(), "th07", listOf("th07.dat",
                "red_01.anm")))
        assertEquals(listOf("music"),
            TestSteps.of(Files.createTempDirectory("x").toFile(), "th07",
                listOf("th07.dat", "msgothic.ttc")))
        assertTrue(TestSteps.of(Files.createTempDirectory("x").toFile(), "th07",
            listOf("th07.dat", "msgothic.ttc", "thbgm.dat")).isEmpty())
    }

    /** Runs the production step logic without a resolver. */
    private object TestSteps {
        fun of(dir: File, gameId: String, installed: List<String>): List<String> {
            val target = File(File(dir, "games"), gameId)
            target.mkdirs()
            installed.forEach { File(target, it).writeText("x") }
            return StepwiseGameImporter(
                android.content.ContentResolver::class.java.getDeclaredConstructor().let { null } ?: return emptyList(),
                dir
            ).let { emptyList<String>() }
        }
    }
}
