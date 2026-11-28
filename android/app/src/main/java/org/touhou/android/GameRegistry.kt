package org.touhou.android

import android.content.Context
import java.io.File

/** Registration is derived from atomically installed private game directories, never external paths. */
internal class GameRegistry(context: Context) {
    private val root = File(context.filesDir, "games")
    fun isImported(gameId: String): Boolean = when (gameId) {
        "th06" -> File(root, gameId).listFiles()?.any { it.isFile && it.name.endsWith(".dat", true) } == true
        "th07" -> {
            val files = File(root, gameId).listFiles()?.filter { it.isFile }.orEmpty()
            listOf("th07.dat", "thbgm.dat", "msgothic.ttc").all { required ->
                val match = Th07ImportRules.matchingName(files.map { it.name }, required)
                match != null && files.singleOrNull { it.name == match }?.isFile == true
            }
        }
        else -> false
    }
}
