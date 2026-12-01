package org.touhou.android

import android.content.ContentResolver
import android.net.Uri
import java.io.File

/** Imports user-owned TH07 1.00b data into private storage. */
internal class Th07Importer(resolver: ContentResolver, filesDir: File) {
    private val importer = TransactionalGameImporter(
        resolver,
        filesDir,
        "th07",
        // Validation is limited to what the engine needs to start; see
        // Th07InstallValidation for why the old full-archive re-parse was wrong.
        Th07InstallValidation::requireReady
    )
    data class Result(val filesCopied: Int, val bytesCopied: Long)

    fun importTree(tree: Uri): Result {
        val result = importer.importTree(tree)
        return Result(result.filesCopied, result.bytesCopied)
    }
}
