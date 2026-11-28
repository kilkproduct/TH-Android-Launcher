package org.touhou.android

import android.content.ContentResolver
import android.net.Uri
import android.provider.DocumentsContract
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.UUID

/** Shared SAF copy-and-swap implementation for user-owned game data. */
internal class TransactionalGameImporter(
    private val resolver: ContentResolver,
    private val filesDir: File,
    private val gameId: String,
    private val validate: (File) -> Unit
) {
    data class Result(val filesCopied: Int, val bytesCopied: Long)

    init { require(gameId.matches(Regex("[a-z0-9]{2,8}"))) }

    fun importTree(tree: Uri): Result {
        val root = File(filesDir, "games")
        if (!root.exists() && !root.mkdirs()) throw IOException("Cannot create private game directory")
        val staging = File(root, ".staging-$gameId-${UUID.randomUUID()}")
        val target = File(root, gameId)
        val backup = File(root, ".previous-$gameId")
        TransactionalInstallSwap.recover(target, backup)
        cleanAbandonedStaging(root)
        if (!staging.mkdir()) throw IOException("Cannot create import staging directory")
        try {
            val stats = Stats()
            copyDirectory(tree, DocumentsContract.getTreeDocumentId(tree), staging, 0, stats)
            TransactionalInstallSwap.install(staging, target, backup, validate = validate)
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
                val childUri = DocumentsContract.buildDocumentUriUsingTree(tree, cursor.getString(idCol))
                val output = File(destination, name)
                if (output.exists()) throw IOException("Duplicate name in selected folder: $name")
                if (mime == DocumentsContract.Document.MIME_TYPE_DIR) {
                    if (!output.mkdir()) throw IOException("Cannot stage directory $name")
                    copyDirectory(tree, cursor.getString(idCol), output, depth + 1, stats)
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

    private fun cleanAbandonedStaging(root: File) {
        root.listFiles()?.filter { it.name.startsWith(".staging-$gameId-") }?.forEach(::deleteRecursively)
    }
    private fun deleteRecursively(file: File) {
        if (file.isDirectory) file.listFiles()?.forEach(::deleteRecursively)
        if (file.exists() && !file.delete()) throw IOException("Cannot remove temporary import data")
    }
    private fun checkCancelled() { if (Thread.currentThread().isInterrupted) throw InterruptedException("Import cancelled") }

    companion object {
        private const val MAX_DEPTH = 32
        private const val MAX_FILES = 100_000
        private const val MAX_TOTAL_BYTES = 2L * 1024 * 1024 * 1024
    }
}
