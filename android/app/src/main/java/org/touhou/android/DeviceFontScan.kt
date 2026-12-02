package org.touhou.android

import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.DocumentsContract
import android.provider.MediaStore
import java.io.File

/**
 * Looks for `msgothic.ttc` in the device's shared storage.
 *
 * The font is not part of a game install: Windows keeps it in
 * `C:\Windows\Fonts`, so a player importing a game folder usually does not have it
 * to import. But the file often already exists somewhere the phone can read — the
 * Downloads folder after copying it across, a downloaded archive that has been
 * extracted, a USB stick — so the app looks before asking the player to find it.
 *
 * Everything here is a *check*, never an install: the result says what was found,
 * and the player decides. A negative answer is not proof the font is absent — a
 * search of shared storage cannot see another app's private files, and on newer
 * Android it cannot see most of shared storage either — so the first-launch screen
 * always offers a picker as well. That is what makes a wrong answer harmless
 * rather than final.
 */
internal object DeviceFontScan {

    /** What the search found, and whether the answer can be trusted as complete. */
    sealed class Result {
        /** A readable copy of the font, as a document URI the installer can open. */
        data class Found(val uri: Uri, val displayPath: String) : Result()

        /**
         * Nothing readable was found. [searchedSharedStorage] is false when the
         * search could not look where the font would be — no permission granted,
         * or a storage model that hides shared files — so "not found" means "not
         * looked for" rather than "not there".
         */
        data class NotFound(val searchedSharedStorage: Boolean) : Result()
    }

    /** The permission that lets the app read shared storage, or null when none is needed. */
    fun storagePermission(): String? = when {
        // Up to Android 12 the legacy read permission still exists and covers the
        // folders a copied font would be in.
        Build.VERSION.SDK_INT <= Build.VERSION_CODES.S_V2 -> android.Manifest.permission.READ_EXTERNAL_STORAGE
        // Android 13 and later replaced it with per-type permissions, none of which
        // grants a general file search. Asking for the old one is a no-op there, so
        // the search is honestly reported as incomplete instead.
        else -> null
    }

    /** True when the app may read shared storage without asking. */
    fun hasStorageAccess(context: Context): Boolean {
        val permission = storagePermission() ?: return false
        return context.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED
    }

    /**
     * Searches shared storage for the font.
     *
     * Two routes, because no single one sees everything: the media database knows
     * about files the system has indexed (a font copied into Downloads usually is),
     * and a directory walk finds files that were never indexed, when the app is
     * allowed to walk at all.
     */
    fun find(context: Context): Result {
        val granted = hasStorageAccess(context)
        val indexed = findInMediaStore(context)
        if (indexed != null) return indexed
        if (granted) {
            walkForFont()?.let { return it }
        }
        return Result.NotFound(searchedSharedStorage = granted)
    }

    /**
     * Asks the media database for the font by name.
     *
     * Matched case-insensitively, because a copy made on a Windows machine is as
     * likely to be `MSGOTHIC.TTC`. Only a file named exactly that is considered: a
     * different font renamed would fail at launch for a reason that points at the
     * wrong file.
     */
    private fun findInMediaStore(context: Context): Result.Found? {
        val collection = MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL)
        val projection = arrayOf(MediaStore.Files.FileColumns._ID, MediaStore.Files.FileColumns.DISPLAY_NAME)
        return try {
            context.contentResolver.query(
                collection,
                projection,
                "${MediaStore.Files.FileColumns.DISPLAY_NAME} LIKE ?",
                // Data column filtering is deprecated and unavailable on scoped
                // storage; the name is enough to find the candidate.
                arrayOf(FontStore.FILE_NAME),
                null
            )?.use { cursor ->
                while (cursor.moveToNext()) {
                    val name = cursor.getString(1) ?: continue
                    if (!name.equals(FontStore.FILE_NAME, ignoreCase = true)) continue
                    val id = cursor.getLong(0)
                    val uri = android.content.ContentUris.withAppendedId(collection, id)
                    return Result.Found(uri, name)
                }
                null
            }
        } catch (failure: Exception) {
            // A missing column or a provider that refuses the query is not an
            // error the player can act on; the directory walk is tried instead.
            null
        }
    }

    /**
     * Walks the usual folders for a file with the font's name.
     *
     * Limited to the folders a copied font actually lands in. A walk of all of
     * shared storage takes long enough to look like a hang, and the result is the
     * same file wherever it is.
     */
    private fun walkForFont(): Result.Found? {
        val roots = listOf(
            Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
            Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOCUMENTS),
            Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DCIM),
            Environment.getExternalStorageDirectory()
        ).filterNotNull()
        for (root in roots) {
            val hit = findBelow(root, depth = 3) ?: continue
            return hit
        }
        return null
    }

    /** Depth-limited search, so a huge folder cannot stall the first screen. */
    private fun findBelow(directory: File, depth: Int): Result.Found? {
        if (depth < 0 || !directory.isDirectory) return null
        val children = try {
            directory.listFiles()
        } catch (failure: Exception) {
            null
        } ?: return null
        // Files first: the font is usually directly in the folder being searched.
        for (child in children) {
            if (!child.isFile) continue
            if (!child.name.equals(FontStore.FILE_NAME, ignoreCase = true)) continue
            if (child.length() == 0L) continue
            return Result.Found(Uri.fromFile(child), child.absolutePath)
        }
        for (child in children) {
            if (!child.isDirectory) continue
            findBelow(child, depth - 1)?.let { return it }
        }
        return null
    }

    /**
     * Searches a folder the player granted, for a readable copy of the font.
     *
     * This is the route that works everywhere, including Android 13 and later
     * where shared storage cannot be searched at all: a folder picker grant covers
     * everything below the chosen folder, and needs no permission. It is also the
     * only route that can see the file the player is actually looking at.
     *
     * Depth-limited like the walk above, and a folder that cannot be read stops
     * that branch rather than failing the search.
     */
    fun findInTree(context: Context, treeUri: Uri, maxDepth: Int = 4): Uri? {
        val rootId = try {
            DocumentsContract.getTreeDocumentId(treeUri)
        } catch (failure: Exception) {
            return null
        }
        return searchChildren(context, treeUri, rootId, maxDepth)
    }

    private fun searchChildren(context: Context, treeUri: Uri, parentId: String, depth: Int): Uri? {
        if (depth < 0) return null
        val resolver = context.contentResolver
        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, parentId)
        val subfolders = mutableListOf<String>()
        try {
            resolver.query(
                childrenUri,
                arrayOf(
                    DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                    DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                    DocumentsContract.Document.COLUMN_MIME_TYPE,
                    DocumentsContract.Document.COLUMN_SIZE
                ),
                null,
                null,
                null
            )?.use { cursor ->
                while (cursor.moveToNext()) {
                    val id = cursor.getString(0) ?: continue
                    val name = cursor.getString(1) ?: continue
                    val isFolder = cursor.getString(2) == DocumentsContract.Document.MIME_TYPE_DIR
                    if (isFolder) {
                        subfolders += id
                        continue
                    }
                    if (!name.equals(FontStore.FILE_NAME, ignoreCase = true)) continue
                    if (cursor.getLong(3) <= 0L) continue
                    return DocumentsContract.buildDocumentUriUsingTree(treeUri, id)
                }
            }
        } catch (failure: Exception) {
            return null
        }
        for (id in subfolders) {
            searchChildren(context, treeUri, id, depth - 1)?.let { return it }
        }
        return null
    }
}
