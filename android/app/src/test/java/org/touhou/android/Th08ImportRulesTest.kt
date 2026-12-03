package org.touhou.android

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * Pure-JVM tests for TH08 folder and individual-file import rules.
 *
 * TH08 keeps `thbgm.fmt` and all SFX inside `th08.dat` (PBGZ) or `th08.pak`
 * (T8PK), and optionally streams BGM from `thbgm.dat` or `thbgm.pak`.
 */
class Th08ImportRulesTest {

    @get:Rule
    val temp = TemporaryFolder()

    @Test
    fun `folder import accepts th08 dat alone without music or font`() {
        val result = FolderImport.plan("th08", listOf("th08.dat", "readme.txt"))
        assertTrue("expected Ready, got $result", result is FolderImport.Result.Ready)
        val plan = (result as FolderImport.Result.Ready).plan
        assertEquals(listOf("th08.dat"), plan.map { it.targetName })
        assertTrue(plan.single().required)
    }

    @Test
    fun `folder import picks up music, font, score, and config when present`() {
        val result = FolderImport.plan(
            "th08",
            listOf("TH08.DAT", "THBGM.DAT", "MSGOTHIC.TTC", "score.dat", "th08.cfg", "th08.exe")
        )
        assertTrue(result is FolderImport.Result.Ready)
        val plan = (result as FolderImport.Result.Ready).plan
        assertEquals(
            listOf("th08.dat", "thbgm.dat", "msgothic.ttc", "score.dat", "th08.cfg"),
            plan.map { it.targetName }
        )
        assertEquals(1, plan.count { it.required })
    }

    @Test
    fun `folder import prefers repacked pak archives over raw dat`() {
        val result = FolderImport.plan(
            "th08",
            listOf("th08.dat", "th08.pak", "thbgm.dat", "thbgm.pak")
        )
        assertTrue(result is FolderImport.Result.Ready)
        val plan = (result as FolderImport.Result.Ready).plan
        assertEquals(listOf("th08.pak", "thbgm.pak"), plan.map { it.targetName })
    }

    @Test
    fun `folder import rejects folder missing th08 dat and th08 pak`() {
        val result = FolderImport.plan("th08", listOf("thbgm.dat", "msgothic.ttc"))
        assertTrue(result is FolderImport.Result.Rejection)
        val reason = (result as FolderImport.Result.Rejection).reason
        assertTrue(reason, reason.contains("th08.dat"))
    }

    @Test
    fun `individual file import accepts th08 dat and optional thbgm dat`() {
        val plan = Th08ImportRules.planIndividualFiles(
            listOf("TH08.DAT", "THBGM.DAT"),
            alreadyHasContent = false
        )
        assertTrue(plan is Th08ImportRules.IndividualPlan.Ready)
        val ready = plan as Th08ImportRules.IndividualPlan.Ready
        assertEquals(listOf("th08.dat", "thbgm.dat"), ready.files.map { it.targetName })
        assertTrue(ready.ignoredNames.isEmpty())
    }

    @Test
    fun `individual file import rejects bgm-only pick before content is installed`() {
        val plan = Th08ImportRules.planIndividualFiles(
            listOf("thbgm.dat"),
            alreadyHasContent = false
        )
        assertTrue(plan is Th08ImportRules.IndividualPlan.Rejected)
        val reason = (plan as Th08ImportRules.IndividualPlan.Rejected).reason
        assertTrue(reason, reason.contains("th08.dat"))
    }

    @Test
    fun `individual file import allows adding thbgm dat later to an existing install`() {
        val plan = Th08ImportRules.planIndividualFiles(
            listOf("thbgm.dat"),
            alreadyHasContent = true
        )
        assertTrue(plan is Th08ImportRules.IndividualPlan.Ready)
        val ready = plan as Th08ImportRules.IndividualPlan.Ready
        assertEquals(listOf("thbgm.dat"), ready.files.map { it.targetName })
    }

    @Test
    fun `individual file import rejects unrelated game archives`() {
        val plan = Th08ImportRules.planIndividualFiles(
            listOf("th07.dat", "readme.txt"),
            alreadyHasContent = false
        )
        assertTrue(plan is Th08ImportRules.IndividualPlan.Rejected)
    }

    @Test
    fun `individual file import prefers pak over dat when both are picked together`() {
        val plan = Th08ImportRules.planIndividualFiles(
            listOf("th08.dat", "th08.pak", "thbgm.dat", "thbgm.pak", "notes.txt"),
            alreadyHasContent = false
        )
        assertTrue(plan is Th08ImportRules.IndividualPlan.Ready)
        val ready = plan as Th08ImportRules.IndividualPlan.Ready
        assertEquals(listOf("th08.pak", "thbgm.pak"), ready.files.map { it.targetName })
        assertEquals(listOf("notes.txt"), ready.ignoredNames)
    }

    @Test
    fun `directory helpers detect content and music archives`() {
        val dir = temp.newFolder("th08")
        assertFalse(Th08ImportRules.hasContent(dir))
        assertFalse(Th08ImportRules.hasMusic(dir))

        File(dir, "th08.dat").writeBytes(ByteArray(32) { 1 })
        assertTrue(Th08ImportRules.hasContent(dir))
        assertFalse(Th08ImportRules.hasMusic(dir))
        assertEquals("th08.dat", Th08ImportRules.contentFile(dir)?.name)

        File(dir, "th08.pak").writeBytes(ByteArray(32) { 2 })
        assertEquals("th08.pak", Th08ImportRules.contentFile(dir)?.name)

        File(dir, "thbgm.dat").writeBytes(ByteArray(32) { 3 })
        assertTrue(Th08ImportRules.hasMusic(dir))
        assertEquals("thbgm.dat", Th08ImportRules.bgmFile(dir)?.name)
    }
}
