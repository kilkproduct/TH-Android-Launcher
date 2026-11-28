package org.touhou.android

import android.content.ContentResolver
import android.net.Uri
import android.provider.DocumentsContract
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.UUID

/** Copies a user-selected TH06 installation into private storage, then swaps it into place. */
internal class Th06Importer(private val resolver: ContentResolver, private val filesDir: File) {
    data class Result(val filesCopied: Int, val bytesCopied: Long)

    fun importTree(tree: Uri): Result {
        val root = File(filesDir, "games")
        if (!root.exists() && !root.mkdirs()) throw IOException("Cannot create private game directory")
        val staging = File(root, ".staging-${UUID.randomUUID()}")
        val target = File(root, "th06")
        val backup = File(root, ".previous-th06")
        recoverInterruptedSwap(target, backup)
        cleanAbandonedStaging(root)
        if (!staging.mkdir()) throw IOException("Cannot create import staging directory")
        try {
            val stats = Stats()
            copyDirectory(tree, DocumentsContract.getTreeDocumentId(tree), staging, 0, stats)
            validateArchiveSet(staging)
            if (backup.exists()) deleteRecursively(backup)
            val hadTarget = target.exists()
            if (hadTarget) move(target, backup)
            try {
                move(staging, target)
            } catch (failure: Exception) {
                if (hadTarget && backup.exists()) move(backup, target)
                throw failure
            }
            if (backup.exists()) deleteRecursively(backup)
            return Result(stats.files, stats.bytes)
        } catch (failure: Exception) {
            if (staging.exists()) deleteRecursively(staging)
            throw failure
        }
    }

    private data class Stats(var files: Int = 0, var bytes: Long = 0)

    private fun copyDirectory(tree: Uri, documentId: String, destination: File, depth: Int, stats: Stats) {
        checkCancelled()
        if (depth > MAX_DEPTH) throw IOException("Selected game folder is nested too deeply")
        val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, documentId)
        resolver.query(children, arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME, DocumentsContract.Document.COLUMN_MIME_TYPE), null, null, null)?.use { cursor ->
            val idCol = cursor.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
            val nameCol = cursor.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
            val mimeCol = cursor.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_MIME_TYPE)
            while (cursor.moveToNext()) {
                checkCancelled()
                val name = Th06ImportRules.safeName(cursor.getString(nameCol) ?: throw IOException("Unnamed item in selected folder"))
                val mime = cursor.getString(mimeCol)
                val childId = cursor.getString(idCol)
                val childUri = DocumentsContract.buildDocumentUriUsingTree(tree, childId)
                val output = File(destination, name)
                if (output.exists()) throw IOException("Duplicate name in selected folder: $name")
                if (mime == DocumentsContract.Document.MIME_TYPE_DIR) {
                    if (!output.mkdir()) throw IOException("Cannot stage directory $name")
                    copyDirectory(tree, childId, output, depth + 1, stats)
                } else {
                    if (++stats.files > MAX_FILES) throw IOException("Selected folder contains too many files")
                    copyFile(childUri, output, stats)
                }
            }
        } ?: throw IOException("Cannot read selected folder")
    }

    private fun copyFile(source: Uri, output: File, stats: Stats) {
        val input = resolver.openInputStream(source) ?: throw IOException("Cannot open selected game file")
        input.use { stream ->
            FileOutputStream(output).use { target ->
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    checkCancelled()
                    val count = stream.read(buffer)
                    if (count < 0) break
                    stats.bytes += count
                    if (stats.bytes > MAX_TOTAL_BYTES) throw IOException("Selected folder exceeds the 2 GiB import limit")
                    target.write(buffer, 0, count)
                }
                target.fd.sync()
            }
        }
    }

    private fun validateArchiveSet(root: File) {
        // The audited engine resolves these archive names relative to its game working directory.
        // Keep validation at the selected installation root; nested matches would not be launchable.
        val archives = root.listFiles()?.filter { it.isFile && it.name.endsWith(".dat", ignoreCase = true) }.orEmpty()
        val archiveNames = archives.map { it.name }
        val required = Th06ImportRules.requiredArchiveSet(archiveNames)
            ?: throw IOException("The selected folder is missing a complete Japanese or English TH06 archive set")
        for (expectedName in required) {
            val foundName = Th06ImportRules.matchingArchiveName(archiveNames, expectedName)
                ?: throw IOException("Required TH06 archive $expectedName was not found")
            val found = archives.first { it.name == foundName }
            if (!Pbg3Native.hasVersionEntry(found.absolutePath)) {
                throw IOException("${found.name} is not a valid TH06 1.02 PBG3 archive")
            }
        }
    }

    private fun recoverInterruptedSwap(target: File, backup: File) {
        if (!target.exists() && backup.exists()) move(backup, target)
        else if (target.exists() && backup.exists()) deleteRecursively(backup)
    }

    private fun cleanAbandonedStaging(root: File) {
        root.listFiles()?.filter { it.name.startsWith(".staging-") }?.forEach(::deleteRecursively)
    }

    private fun deleteRecursively(file: File) {
        if (file.isDirectory) file.listFiles()?.forEach(::deleteRecursively)
        if (file.exists() && !file.delete()) throw IOException("Cannot remove temporary import data")
    }

    private fun move(from: File, to: File) {
        try { Files.move(from.toPath(), to.toPath(), StandardCopyOption.ATOMIC_MOVE) }
        catch (_: AtomicMoveNotSupportedException) { Files.move(from.toPath(), to.toPath()) }
    }

    private fun checkCancelled() { if (Thread.currentThread().isInterrupted) throw InterruptedException("Import cancelled") }

    companion object {
        private const val MAX_DEPTH = 32
        private const val MAX_FILES = 100_000
        private const val MAX_TOTAL_BYTES = 2L * 1024 * 1024 * 1024
    }
}
