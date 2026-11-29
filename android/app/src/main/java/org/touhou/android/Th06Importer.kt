package org.touhou.android

import android.content.ContentResolver
import android.net.Uri
import java.io.File
import java.io.IOException

/** TH06-specific archive acceptance rules on the common transactional SAF importer. */
internal class Th06Importer(resolver: ContentResolver, filesDir: File) {
    private val importer = TransactionalGameImporter(resolver, filesDir, "th06", ::validateArchiveSet)
    data class Result(val filesCopied: Int, val bytesCopied: Long)

    fun importTree(tree: Uri): Result {
        val result = importer.importTree(tree)
        return Result(result.filesCopied, result.bytesCopied)
    }

    private fun validateArchiveSet(root: File) {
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
}
