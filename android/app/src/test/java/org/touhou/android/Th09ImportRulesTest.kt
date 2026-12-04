package org.touhou.android

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class Th09ImportRulesTest {

    @get:Rule
    val tempDir = TemporaryFolder()

    @Test
    fun `plans required th09 dat with optional music font score and config`() {
        val result = FolderImport.planForFolder(
            "th09",
            listOf(
                FolderImport.Candidate("TH09.DAT", "."),
                FolderImport.Candidate("THBGM.DAT", "BGM"),
                FolderImport.Candidate("MSGOTHIC.TTC", "."),
                FolderImport.Candidate("score.dat", "."),
                FolderImport.Candidate("th09.cfg", "."),
                FolderImport.Candidate("readme.txt", "."),
            )
        )
        assertTrue(result is FolderImport.Result.Ready)
        val plan = (result as FolderImport.Result.Ready).plan
        assertEquals(listOf("th09.dat", "thbgm.dat", "msgothic.ttc", "score.dat", "th09.cfg"), plan.map { it.targetName })
        assertTrue(plan.first { it.targetName == "th09.dat" }.required)
        assertFalse(plan.first { it.targetName == "thbgm.dat" }.required)
        assertEquals("BGM", plan.first { it.targetName == "thbgm.dat" }.directory)
    }

    @Test
    fun `prefers root thbgm dat over BGM subfolder copy`() {
        val result = FolderImport.planForFolder(
            "th09",
            listOf(
                FolderImport.Candidate("th09.dat", "."),
                FolderImport.Candidate("thbgm.dat", "BGM"),
                FolderImport.Candidate("thbgm.dat", "."),
            )
        )
        assertTrue(result is FolderImport.Result.Ready)
        val bgm = (result as FolderImport.Result.Ready).plan.first { it.targetName == "thbgm.dat" }
        assertEquals(".", bgm.directory)
    }

    @Test
    fun `rejects empty folder or folder missing th09 dat`() {
        val empty = FolderImport.planForFolder("th09", emptyList())
        assertTrue(empty is FolderImport.Result.Rejection)

        val wrongGame = FolderImport.planForFolder(
            "th09",
            listOf(FolderImport.Candidate("th08.dat", "."), FolderImport.Candidate("thbgm.dat", "."))
        )
        assertTrue(wrongGame is FolderImport.Result.Rejection)
        assertTrue((wrongGame as FolderImport.Result.Rejection).reason.contains("th09.dat"))
    }

    @Test
    fun `detects installed content and music in private directory`() {
        val dir = tempDir.newFolder("th09")
        assertFalse(Th09ImportRules.hasContent(dir))
        assertFalse(Th09ImportRules.hasMusic(dir))
        assertNull(Th09ImportRules.contentFile(dir))

        File(dir, "th09.dat").writeBytes(ByteArray(32) { 1 })
        assertTrue(Th09ImportRules.hasContent(dir))
        assertFalse(Th09ImportRules.hasMusic(dir))

        File(dir, "thbgm.dat").writeBytes(ByteArray(32) { 2 })
        assertTrue(Th09ImportRules.hasMusic(dir))
    }
}
