package org.touhou.android

import android.content.Context
import java.io.File

/** Registration is derived from atomically installed private game directories, never external paths. */
internal class GameRegistry(context: Context) {
    private val root = File(context.filesDir, "games")
    fun isImported(gameId: String): Boolean = when (gameId) {
        "th06" -> {
            val dir = File(root, gameId)
            val names = dir.listFiles()?.filter { it.isFile && it.length() > 0L }?.map { it.name }.orEmpty()
            val required = Th06ImportRules.requiredArchiveSet(names)
            required != null && required.all { wanted -> Th06ImportRules.matchingArchiveName(names, wanted) != null }
        }
        "th07" -> {
            // th07.dat and the font decide whether the engine can start. Music is
            // asked for separately and stays optional, so it must not gate Play.
            val files = File(root, gameId).listFiles()?.filter { it.isFile }.orEmpty()
            val names = files.map { it.name }
            val launchFiles = listOf(Th07ImportRules.gameFile, Th07ImportRules.fontFile)
            launchFiles.all { required ->
                val actual = Th07ImportRules.matchingName(names, required)
                actual != null && (files.firstOrNull { it.name == actual }?.length() ?: 0L) > 0L
            }
        }
        else -> false
    }
}
