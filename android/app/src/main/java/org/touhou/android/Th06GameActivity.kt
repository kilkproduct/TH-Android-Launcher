package org.touhou.android

import java.io.File
import org.libsdl.app.SDLActivity

/**
 * Launches the native TH06 gameplay engine (libth06main.so).
 *
 * This activity owns no import or validation logic: it re-reads the already
 * validated six archives from `filesDir/games/th06` and hands their absolute
 * paths to the engine through [getArguments]. The engine re-validates every
 * archive before gameplay starts, so a changed or deleted file fails closed
 * with an on-screen data error instead of running against bad state.
 */
class Th06GameActivity : SDLActivity() {

    override fun getLibraries(): Array<String> = arrayOf("SDL3", "th06main")

    override fun getArguments(): Array<String> {
        val root = File(filesDir, "games/th06")
        val names = root.listFiles()
            ?.filter { it.isFile && it.length() > 0L }
            ?.map { it.name }
            .orEmpty()
        val required = Th06ImportRules.requiredArchiveSet(names) ?: return arrayOf()
        // Build the argument vector in the role order the engine expects. If any
        // archive is unresolvable, return nothing so the engine fails closed with
        // its data-error screen instead of receiving a partial path list.
        val paths = required.map { expected ->
            val actual = Th06ImportRules.matchingArchiveName(names, expected) ?: return arrayOf()
            File(root, actual).absolutePath
        }
        return paths.toTypedArray()
    }
}
