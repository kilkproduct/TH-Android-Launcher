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
            ?: throw IOException(
                "This folder is not a complete TH06 1.02 install. " +
                    Th06ImportRules.describeProblem(archiveNames) +
                    " Select the folder that holds all six CM/ED/IN/MD/ST/TL archives."
            )
        for (expectedName in required) {
            val foundName = Th06ImportRules.matchingArchiveName(archiveNames, expectedName)
                ?: throw IOException("Required TH06 archive $expectedName was not found")
            val found = archives.first { it.name == foundName }
            if (!Pbg3Native.hasVersionEntry(found.absolutePath)) {
                throw IOException(
                    "${found.name} is not a TH06 1.02 PBG3 archive. " +
                        "Check that you selected the original game folder rather than a patch or another Touhou game."
                )
            }
        }
    }
}
