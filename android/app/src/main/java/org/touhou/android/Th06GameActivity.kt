package org.touhou.android

import android.content.Intent
import java.io.File
import org.libsdl.app.sdl2.SDLActivity

/**
 * Launches the real TH06 engine: the GensokyoClub/th06 portable port, pinned as
 * a submodule and built for arm64-v8a.
 *
 * The engine is an SDL2 program whose `main()` reads the user's own imported
 * archives, so this activity hands the engine its storage roots and lets
 * SDLActivity run `main()` on the SDL thread. It deliberately lives in SDL2's
 * own glue package ([org.libsdl.app.sdl2]); the SDL3 glue in `org.libsdl.app`
 * belongs to TH07 and cannot drive an SDL2 engine.
 */
class Th06GameActivity : SDLActivity() {

    private val saveRoot: File by lazy { File(filesDir, "saves/th06") }

    override fun onCreate(savedInstanceState: android.os.Bundle?) {
        // Storage roots must be known before the engine's main() opens any file.
        saveRoot.mkdirs()
        Th06Native.setStoragePaths(File(filesDir, "games/th06").absolutePath, saveRoot.absolutePath)
        super.onCreate(savedInstanceState)
    }

    override fun getLibraries(): Array<String> = arrayOf("SDL2", "SDL2_image", "SDL2_ttf", "th06main")

    /**
     * The engine returns from `main()` when it cannot start — a missing archive,
     * a corrupt config, or no usable GL context — and SDLActivity then finishes
     * this activity. To the player that is "Play just closes".
     *
     * The storage adapter records exactly which required file failed, so the
     * launcher can say so instead of leaving an unexplained exit. Music and sound
     * effects never set that flag: they are optional, so their absence must not
     * be reported as a failure to start.
     */
    override fun onDestroy() {
        super.onDestroy()
        val missing = runCatching { Th06Native.lastLaunchFailure() }.getOrDefault("")
        if (missing.isEmpty()) return
        startActivity(
            Intent(this, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                .putExtra(MainActivity.EXTRA_LAUNCH_FAILURE_TITLE, "Embodiment of Scarlet Devil")
                .putExtra(MainActivity.EXTRA_LAUNCH_FAILURE_REASON, describe(missing))
                .putExtra(MainActivity.EXTRA_LAUNCH_FAILURE_LOG, File(saveRoot, "log.txt").absolutePath)
        )
    }

    private fun describe(missing: String): String = when {
        missing.contains("thbgm", ignoreCase = true) ->
            "The music archive $missing failed to open. Launch the game again without it, or " +
                "re-import thbgm.dat."
        else ->
            "The engine needed $missing but could not open it. Re-import that file."
    }
}
