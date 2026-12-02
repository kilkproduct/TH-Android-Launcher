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
 * Which archive is which is decided by name, because that is what the engine
 * itself matches on: real installs spell the same archive 紅魔郷IN.DAT,
 * KOUMAKYO_IN.dat, th06c_IN.DAT or TOLOL_TL.DAT, and all of those are accepted.
 * The PBG3 index is then read from each copy to catch a file whose name matches
 * but whose contents are not an archive.
 *
 * Only the files the engine cannot start without are required. Music is copied
 * when it is present and is never asked for separately, because the engine runs
 * silently without it.
 */
internal class FolderGameImporter(private val resolver: ContentResolver) {

    sealed class Outcome {
        /**
         * [names] are the files written. [musicIncluded] distinguishes a folder
         * that had the BGM archive from one that did not, so the launcher can say
         * which state Play will be in instead of leaving it to be discovered.
         */
        data class Installed(
            val names: List<String>,
            val musicIncluded: Boolean,
            /** True when TH06 was installed without the font it draws text with. */
            val missingFont: Boolean = false
        ) : Outcome()

        /** Nothing was written. [reason] is shown to the player as-is. */
        data class Rejected(val reason: String) : Outcome()
    }

    /**
     * Imports the folder at [treeUri] for [gameId].
     *
     * Everything is copied to a temporary name and only moved into place once the
     * whole folder has been read, so a failure halfway through cannot leave a
     * half-installed game that looks complete. A file that is already installed is
     * left alone unless the folder holds a different copy, so re-opening the
     * picker costs no copy at all in the common case.
     */
    fun import(gameId: String, treeUri: Uri, gamesRoot: File): Outcome {
        require(gameId == "th06" || gameId == "th07") { "Unsupported title $gameId" }
        val documents = listFolder(treeUri)
        if (documents.isEmpty()) {
            return Outcome.Rejected("That folder is empty or cannot be read. Pick the folder with your game files.")
        }
        val plan = when (val result = FolderImport.plan(gameId, documents.map { it.second })) {
            is FolderImport.Result.Rejection -> return Outcome.Rejected(result.reason)
            is FolderImport.Result.Ready -> result.plan
        }

        val target = File(File(gamesRoot, "games"), gameId)
        if (!target.isDirectory && !target.mkdirs()) {
            throw IOException("Cannot create the private game directory")
        }
        // By name: the plan names the file to take, and the folder may hold files
        // the plan leaves alone.
        val sourceByName = documents.associate { (uri, name) -> name to uri }
        val existing = target.listFiles()?.filter { it.isFile }?.associateBy { it.name }.orEmpty()

        val staged = mutableListOf<Pair<File, File>>() // temp -> final
        val kept = mutableListOf<String>()
        try {
            for (step in plan) {
                val uri = sourceByName[step.sourceName]
                    ?: return discardAndReject(staged, "${step.sourceName} disappeared while it was being read.")
                val destination = File(target, step.targetName)
                val offeredSize = sizeOf(uri)
                val already = existing[step.targetName]
                if (already != null && already.length() > 0L && already.length() == offeredSize) {
                    // Same name and same size: the installed copy is already this
                    // file, so there is nothing to rewrite.
                    kept += already.name
                    continue
                }
                val temp = File(target, ".incoming-${step.targetName}")
                // Tracked before the copy starts, so a failure mid-copy still
                // leaves nothing behind.
                staged += temp to destination
                val input = resolver.openInputStream(uri)
                    ?: return discardAndReject(staged, "${step.sourceName} could not be opened.")
                input.use { source -> temp.outputStream().use { output -> source.copyTo(output) } }
            }
        } catch (failure: Exception) {
            discard(staged)
            throw failure
        }

        val unreadable = if (gameId == "th06") verifyArchives(staged) else emptySet()
        FolderImport.unreadableReason(plan, unreadable)?.let { reason ->
            discard(staged)
            return Outcome.Rejected(reason)
        }

        // Move into place only now that every file was read and looked at.
        for ((temp, destination) in staged) {
            if (destination.exists() && !destination.delete()) {
                discard(staged)
                throw IOException("Cannot replace ${destination.name}")
            }
            if (!temp.renameTo(destination)) {
                discard(staged)
                throw IOException("Cannot install ${destination.name}")
            }
        }
        val installed = kept + staged.map { it.second.name }
        return Outcome.Installed(
            names = installed.sorted(),
            musicIncluded = plan.any { it.role == ImportSteps.STEP_MUSIC },
            missingFont = gameId == "th06" && plan.none { it.role == ImportSteps.STEP_FONT }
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
            arrayOf(
                DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                DocumentsContract.Document.COLUMN_MIME_TYPE
            ),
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
                // A subfolder is not a game file. It is skipped rather than
                // copied, because opening it as an archive would fail in a way
                // that reads as "your copy is broken".
                if (cursor.getString(2) == DocumentsContract.Document.MIME_TYPE_DIR) continue
                val id = cursor.getString(0) ?: continue
                documents += DocumentsContract.buildDocumentUriUsingTree(treeUri, id) to name
            }
        }
        return documents
    }

    /**
     * Which of the staged copies are not readable PBG3 archives.
     *
     * Real installs contain files that are not archives at all: a readme, a `.dat`
     * belonging to another game, a truncated copy. Installing one and letting the
     * engine fail later turns into an unexplained exit, so the landed copy is
     * parsed here. This is why the copies are staged first: the check runs on the
     * file that would actually be installed, without copying anything twice.
     */
    private fun verifyArchives(staged: List<Pair<File, File>>): Set<String> {
        val unreadable = mutableSetOf<String>()
        for ((temp, destination) in staged) {
            if (!destination.name.endsWith(".dat", ignoreCase = true)) continue
            if (Th06ImportRules.isMusicArchive(destination.name)) continue
            val entries = runCatching { Pbg3Native.indexEntryNames(temp.absolutePath) }
                .getOrDefault(emptyArray())
            if (entries.isEmpty()) unreadable += destination.name
        }
        return unreadable
    }

    /**
     * Size of a document without reading it.
     *
     * Used only to decide whether an installed copy is already the file being
     * offered. A null means the size is unknown, which makes the caller copy the
     * file: guessing "unchanged" from a name alone could keep a stale archive.
     */
    private fun sizeOf(uri: Uri): Long? = runCatching {
        resolver.query(uri, arrayOf(DocumentsContract.Document.COLUMN_SIZE), null, null, null)
            ?.use { cursor -> if (cursor.moveToFirst() && !cursor.isNull(0)) cursor.getLong(0) else null }
    }.getOrNull()

    private fun discard(staged: List<Pair<File, File>>) {
        staged.forEach { it.first.delete() }
    }

    private fun discardAndReject(staged: List<Pair<File, File>>, reason: String): Outcome {
        discard(staged)
        return Outcome.Rejected(reason)
    }
}
