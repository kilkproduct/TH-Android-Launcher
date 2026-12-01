package org.touhou.android

import java.io.File
import org.libsdl.app.sdl2.SDLActivity

/**
 * Launches the real TH06 engine: the GensokyoClub/th06 portable port, pinned as
 * a submodule and built for arm64-v8a.
 *
 * The engine is an SDL2 program whose `main()` reads the user's own imported
 * archives, so this activity only does two things: hand the engine its storage
 * roots, and let SDLActivity run `main()` on the SDL thread. It deliberately
 * lives in SDL2's own glue package ([org.libsdl.app.sdl2]); the SDL3 glue in
 * `org.libsdl.app` belongs to TH07 and cannot drive an SDL2 engine.
 */
class Th06GameActivity : SDLActivity() {

    override fun onCreate(savedInstanceState: android.os.Bundle?) {
        // Storage roots must be known before the engine's main() opens any file.
        val dataRoot = File(filesDir, "games/th06")
        val saveRoot = File(filesDir, "saves/th06")
        saveRoot.mkdirs()
        Th06Native.setStoragePaths(dataRoot.absolutePath, saveRoot.absolutePath)
        super.onCreate(savedInstanceState)
    }

    override fun getLibraries(): Array<String> = arrayOf("SDL2", "SDL2_image", "SDL2_ttf", "th06main")
}
