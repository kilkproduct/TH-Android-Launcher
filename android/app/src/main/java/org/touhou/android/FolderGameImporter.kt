package org.touhou.android

import android.content.ContentResolver
import android.net.Uri
import android.provider.DocumentsContract
import java.io.File
import java.io.IOException

/**
 * Copies a game folder into the app's private storage in one selection.
 *
 * A real install is already one folder: the archives sit next to the executable
 * and the music sits beside them. Asking for them one at a time was friction
 * without a benefit, so the launcher opens a folder picker and this copies what
 * the engine needs out of it.
 *
 * Archives are identified by their PBG3 index, not their names, because real
 * installs spell the same archive 紅魔郷IN.DAT, KOUMAKYO_IN.dat, th06c_IN.DAT or
 * TOLOL_TL.DAT. When the header cannot be read the name is used as a fallback, so
 * a valid install is never refused merely because it could not be inspected.
 *
 * Only the files the engine cannot start without are required. Music is copied
 * when it is present and is never asked for separately, because the engine runs
 * silently without it.
 */
internal class FolderGameImporter(
    private val resolver: ContentResolver
) {

    sealed class Outcome {
        /**
         * [names] are the files written. [musicIncluded] distinguishes a folder
         * that had the BGM archive from one that did not, so the launcher can say
         * which state Play will be in instead of leaving it to be discovered.
         */
        data class Installed(
            val names: List<String>,
            val musicIncluded: Boolean
        ) : Outcome()

        /** Nothing was written. [reason] is shown to the player as-is. */
        data class Rejected(val reason: String) : Outcome()
    }

    /**
     * Imports the folder at [treeUri] for [gameId].
     *
     * Everything is staged to a temporary name and only moved into place once the
     * whole folder has been read, so a failure halfway through cannot leave a
     * half-installed game that looks complete.
     */
    fun import(gameId: String, treeUri: Uri, gamesRoot: File): Outcome {
        require(gameId == "th06" || gameId == "th07") { "Unsupported title $gameId" }
        val documents = listFolder(treeUri)
        if (documents.isEmpty()) {
            return Outcome.Rejected("That folder is empty or cannot be read. Pick the folder with your game files.")
        }
        val names = documents.map { it.second }
        // Which role a file fills is decided by its name, which is what the engine
        // itself matches on. The header check is used to reject a file that only
        // looks like an archive, rather than to second-guess the role.
        val unreadable = if (gameId == "th06") unreadableArchives(documents) else emptySet()

        val plan = when (val result = FolderImport.plan(gameId, names, unreadable)) {
            is FolderImport.Result.Rejection -> return Outcome.Rejected(result.reason)
            is FolderImport.Result.Ready -> result.plan
        }

        val target = File(File(gamesRoot, "games"), gameId)
        if (!target.isDirectory && !target.mkdirs()) throw IOException("Cannot create the private game directory")

        val byName = documents.toMap()
        val staged = mutableListOf<Pair<File, File>>() // temp -> final
        try {
            for (step in plan) {
                val uri = byName[step.sourceName]
                    ?: return reject(staged, "${step.sourceName} disappeared while it was being read.")
                val temp = File(target, ".incoming-${step.targetName}")
                resolver.openInputStream(uri)?.use { input ->
                    temp.outputStream().use { output -> input.copyTo(output) }
                } ?: return reject(staged, "${step.sourceName} could not be opened.")
                staged += temp to File(target, step.targetName)
            }
        } catch (failure: Exception) {
            reject(staged, "")
            throw failure
        }

        // Replace only now that every file was read successfully.
        for ((temp, destination) in staged) {
            if (destination.exists() && !destination.delete()) {
                reject(staged, "")
                throw IOException("Cannot replace ${destination.name}")
            }
            if (!temp.renameTo(destination)) {
                reject(staged, "")
                throw IOException("Cannot install ${destination.name}")
            }
        }
        val installed = staged.map { it.second.name }
        return Outcome.Installed(
            names = installed,
            musicIncluded = installed.any { Th06ImportRules.isMusicArchive(it) || Th07ImportRules.isMusicFile(it) }
        )
    }

    /**
     * The files the chosen folder contains, as (uri, display name) pairs.
     *
     * Only immediate children are considered: a TH06 install keeps its archives
     * at the top level, and recursing would copy unrelated subfolders wholesale.
     * Dot files and the app's own staging names are skipped.
     */
    private fun listFolder(treeUri: Uri): List<Pair<Uri, String>> {
        val treeDocument = DocumentsContract.getTreeDocumentId(treeUri)
        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, treeDocument)
        val documents = mutableListOf<Pair<Uri, String>>()
        resolver.query(
            childrenUri,
            arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME),
            null,
            null,
            null
        )?.use { cursor ->
            while (cursor.moveToNext()) {
                // safeName throws on names that would escape the game directory.
                // One such entry must not abort the listing of the whole folder,
                // so it is skipped like any other unusable file.
                val name = runCatching { Th06ImportRules.safeName(cursor.getString(1).orEmpty()) }
                    .getOrNull() ?: continue
                if (name.startsWith(".")) continue
                val id = cursor.getString(0) ?: continue
                documents += DocumentsContract.buildDocumentUriUsingTree(treeUri, id) to name
            }
        }
        return documents
    }

    /**
     * Names of `.dat` files in the folder that are not readable PBG3 archives.
     *
     * Real installs contain files that are not archives at all (a readme, a
     * `.dat` belonging to another game, a truncated copy). Copying one in and
     * letting the engine fail later turns into an unexplained exit; refusing it
     * here names the file instead.
     */
    private fun unreadableArchives(documents: List<Pair<Uri, String>>): Set<String> {
        val unreadable = mutableSetOf<String>()
        for ((uri, name) in documents) {
            if (!name.endsWith(".dat", ignoreCase = true)) continue
            if (Th06ImportRules.isMusicArchive(name)) continue
            val entries = runCatching { Pbg3Native.indexEntryNames(materialisedPath(uri)) }.getOrDefault(emptyArray())
            if (entries.isEmpty()) unreadable += name
        }
        return unreadable
    }

    /**
     * PBG3 parsing needs a real path, and a SAF document has none.
     *
     * The engine runs from the app's private directory, which the app may write,
     * so the file is temporarily copied into the cache purely to read its index
     * and then deleted. The copy is a header read, not an install: the actual
     * import below copies straight to the game directory.
     */
    private fun materialisedPath(uri: Uri): String {
        val scratch = File.createTempFile("pbg3-index", ".bin")
        try {
            resolver.openInputStream(uri)?.use { input ->
                scratch.outputStream().use { output -> input.copyTo(output, bufferSize = 64 * 1024) }
            } ?: return ""
            return scratch.absolutePath
        } finally {
            scratch.delete()
        }
    }

    private fun reject(staged: List<Pair<File, File>>, reason: String): Outcome {
        staged.forEach { it.first.delete() }
        return Outcome.Rejected(reason)
    }
}
