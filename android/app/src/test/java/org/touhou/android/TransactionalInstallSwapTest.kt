package org.touhou.android

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption

class TransactionalInstallSwapTest {
    @Test fun failedStagingInstallRestoresPreviousGameDirectory() {
        val root = Files.createTempDirectory("touhou-swap-test").toFile()
        try {
            val target = File(root, "th07").apply { mkdir() }
            File(target, "marker").writeText("previous valid install")
            val staging = File(root, ".staging").apply { mkdir() }
            File(staging, "marker").writeText("new install")
            val backup = File(root, ".previous")

            val move: (File, File) -> Unit = { from, to ->
                if (from == staging && to == target) throw IOException("simulated staging rename failure")
                Files.move(from.toPath(), to.toPath(), StandardCopyOption.ATOMIC_MOVE)
            }
            try {
                TransactionalInstallSwap.install(staging, target, backup, moveFile = move)
                throw AssertionError("expected failed staging swap")
            } catch (failure: IOException) {
                assertEquals("simulated staging rename failure", failure.message)
            }

            assertEquals("previous valid install", File(target, "marker").readText())
            assertFalse("rollback must consume backup", backup.exists())
            assertTrue("staging remains available for importer cleanup", staging.exists())
        } finally {
            root.deleteRecursively()
        }
    }

    @Test fun rejectedIncompleteImportLeavesExistingInstallUntouched() {
        val root = Files.createTempDirectory("touhou-swap-invalid").toFile()
        try {
            val target = File(root, "th07").apply { mkdir() }
            File(target, "marker").writeText("previous valid install")
            val staging = File(root, ".staging").apply { mkdir() }
            File(staging, "marker").writeText("incomplete import")
            val backup = File(root, ".previous")

            try {
                TransactionalInstallSwap.install(staging, target, backup, validate = {
                    throw IOException("simulated incomplete game data")
                })
                throw AssertionError("expected validation failure")
            } catch (failure: IOException) {
                assertEquals("simulated incomplete game data", failure.message)
            }

            assertEquals("previous valid install", File(target, "marker").readText())
            assertFalse(backup.exists())
            assertTrue(staging.exists())
        } finally {
            root.deleteRecursively()
        }
    }

    @Test fun recoversWhenProcessStoppedAfterOldDirectoryWasBackedUp() {
        val root = Files.createTempDirectory("touhou-swap-recovery").toFile()
        try {
            val target = File(root, "th07")
            val backup = File(root, ".previous").apply { mkdir() }
            File(backup, "marker").writeText("previous valid install")

            TransactionalInstallSwap.recover(target, backup)

            assertEquals("previous valid install", File(target, "marker").readText())
            assertFalse(backup.exists())
        } finally {
            root.deleteRecursively()
        }
    }

    @Test fun successfulRepeatedInstallReplacesOldDirectoryAndCleansBackup() {
        val root = Files.createTempDirectory("touhou-swap-success").toFile()
        try {
            val target = File(root, "th07").apply { mkdir() }
            File(target, "marker").writeText("old")
            val staging = File(root, ".staging").apply { mkdir() }
            File(staging, "marker").writeText("new")
            val backup = File(root, ".previous")

            TransactionalInstallSwap.install(staging, target, backup)

            assertEquals("new", File(target, "marker").readText())
            assertFalse(backup.exists())
            assertFalse(staging.exists())
        } finally {
            root.deleteRecursively()
        }
    }
}
