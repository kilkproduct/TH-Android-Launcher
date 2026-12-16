package org.touhou.android

import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.widget.RelativeLayout
import java.io.File
import java.util.zip.ZipFile
import org.libsdl.app.sdl2.SDLActivity

/**
 * Which of the launcher's own Rust engines a screen runs.
 *
 * The three engines are separate Cargo crates that each export `SDL_main` and are
 * packaged as one shared library per title:
 *
 *  * [TH075] — 2D fighting game, four attack buttons, one plane;
 *  * [TH19] — competitive versus danmaku, including the launcher's own multiplayer;
 *  * [TH20] — vertical danmaku with the Incident Stone equipment system.
 *
 * They are not ports of the original executables: they are written against the
 * documented mechanics and draw everything from primitives. The APK therefore ships no
 * Touhou assets for them; what it does ship is the check, because each engine reads the
 * player's own import at `<filesDir>/games/<id>` on startup and refuses to draw a frame
 * without it (`EXIT_DATA_MISSING`, with `last_error.txt` for this Activity's launcher to
 * show). The engine resolves that directory through `tha_data::manifest::games_dir`, so
 * the Kotlin side and the Rust side cannot disagree about where an import lives.
 */
enum class RustEngine(
    val id: String,
    val title: String,
    val library: String,
    /**
     * The caption of the touch board's special button.
     *
     * Each engine names its own mechanic — TH07.5 a spell, TH19 an ability card, TH20
     * the Incident Stones — so the word lives here beside the engine instead of in a
     * `when` in the touch board that has to be extended for every new engine.
     */
    val specialActionLabel: String,
) {
    TH075("tha075", "TH07.5", "tha075", "Spell"),
    TH19("tha19", "TH19", "tha19", "Ability"),
    TH20("tha20", "TH20", "tha20", "Stone");

    /**
     * The launcher's id for the *game* this engine plays (`th075`, `th19`, `th20`).
     *
     * The engine's own id names its save directory; the game's id names the imported data
     * and what the diagnostic report calls the selected title. They differ by the `a`.
     */
    val gameId: String get() = "th" + id.removePrefix("tha")

    /**
     * True when this build actually carries the engine's shared library.
     *
     * SDLActivity resolves the entry point from the APK's `lib/<abi>/` entries, so the
     * APK is what gets asked. A build without the engine then says so on the launcher
     * screen rather than starting a game thread that cannot exist.
     */
    fun isBundled(context: Context): Boolean {
        val apk = File(context.applicationInfo.sourceDir)
        if (!apk.isFile) return false
        val entry = "lib/" + abi(context) + "/lib" + library + ".so"
        return runCatching {
            ZipFile(apk).use { zip -> zip.getEntry(entry) != null }
        }.getOrDefault(false)
    }

    private fun abi(context: Context): String {
        val supported = Build.SUPPORTED_ABIS
        val packaged = context.applicationInfo.nativeLibraryDir ?: ""
        // Prefer the ABI the installer actually extracted for this device.
        for (abi in supported) {
            if (packaged.contains(abi)) return abi
        }
        return supported.firstOrNull() ?: "arm64-v8a"
    }

    companion object {
        fun fromId(id: String?): RustEngine? = entries.firstOrNull { it.id == id }
    }
}

/**
 * Hosts one of the launcher's Rust engines.
 *
 * The Activity is thin on purpose: SDL2's Java glue creates the surface, loads the
 * libraries and calls the library's `SDL_main` on a game thread; everything after that
 * — simulation, rendering into a software framebuffer, audio, input mapping, pause and
 * resume — happens inside Rust (see `tha-platform`). Kotlin keeps the Android-specific
 * parts it already owned: lifecycle, the touch board, settings, and telling the engine
 * where its files directory is.
 *
 * The files directory reaches the engine twice, because either path can be the one that
 * works on a given device: as `THA_ROOT` in the environment (set before the game thread
 * starts) and as `--root=<path>` in the engine's arguments.
 */
class RustEngineActivity : SDLActivity() {

    private lateinit var engine: RustEngine

    /**
     * True when this launch is an inspection, not a game.
     *
     * Developer Mode's Play button starts this Activity with [EXTRA_INSPECT] set; the
     * engine then writes the inspection document and returns without initialising the
     * host, so no window is created and no frame is simulated. SDLActivity finishes the
     * Activity when the native entry point returns, and the launcher reads the result.
     */
    private var inspecting = false

    override fun onCreate(savedInstanceState: Bundle?) {
        val requested = RustEngine.fromId(intent.getStringExtra(EXTRA_ENGINE))
        engine = requested ?: RustEngine.TH075
        inspecting = intent.getBooleanExtra(EXTRA_INSPECT, false)
        // The switch is read here, at the moment of the launch, not when the button was
        // drawn. Turning Developer Mode off and pressing Play again therefore starts the
        // game, and a stale inspection intent cannot run one.
        if (inspecting && !developerModeEnabled()) {
            reportFailure(
                "Developer Mode was turned off, so " + engine.title + " was not inspected."
            )
            return
        }
        // Both of these have to be in place before SDLActivity starts the game thread,
        // which happens inside super.onCreate.
        runCatching { SDLActivity.nativeSetenv("THA_ROOT", filesDir.absolutePath) }
        // The diagnostic report's environment section, and the gate it obeys. Set here so
        // the engine reads the switch at the moment of launch: disabling Developer Mode and
        // starting the title again is enough to stop reports being written.
        runCatching { SDLActivity.nativeSetenv("THA_DEVELOPER_MODE", if (developerModeEnabled()) "1" else "0") }
        runCatching { SDLActivity.nativeSetenv("THA_APP_VERSION", installedVersionName()) }
        runCatching { SDLActivity.nativeSetenv("THA_ANDROID_RELEASE", android.os.Build.VERSION.RELEASE ?: "") }
        runCatching { SDLActivity.nativeSetenv("THA_ANDROID_SDK", android.os.Build.VERSION.SDK_INT.toString()) }
        runCatching { SDLActivity.nativeSetenv("THA_DEVICE_MODEL", android.os.Build.MODEL ?: "") }
        runCatching {
            SDLActivity.nativeSetenv(
                "THA_ABIS",
                (android.os.Build.SUPPORTED_ABIS ?: emptyArray()).joinToString(","),
            )
        }
        runCatching { SDLActivity.nativeSetenv("THA_SELECTED_GAME", engine.gameId) }
        runCatching { File(filesDir, "saves/" + engine.id).mkdirs() }
        super.onCreate(savedInstanceState)
        if (SDLActivity.mBrokenLibraries) {
            reportFailure("The " + engine.title + " engine's libraries could not be loaded.")
            return
        }
        runCatching { SDLActivity.setWindowStyle(true) }
        // An inspection has no game to touch: the board would sit over a black screen for
        // the second the report takes to write.
        if (!inspecting) {
            attachTouchBoard()
        }
    }

    override fun getLibraries(): Array<String> = arrayOf("SDL2", engine.library)

    override fun getMainFunction(): String = "SDL_main"

    override fun getArguments(): Array<String> {
        val arguments = mutableListOf("--root=" + filesDir.absolutePath)
        if (inspecting) {
            // The engine decides what this may write: `--inspect` only asks for the
            // document, and `THA_DEVELOPER_MODE` (set above) is what permits it.
            arguments += "--inspect"
        }
        return arguments.toTypedArray()
    }

    /** Re-reads the developer switch, so a stale activity cannot enable reports. */
    private fun developerModeEnabled(): Boolean =
        DeveloperMode.isEnabled(getSharedPreferences(TouchPreferences.FILE, MODE_PRIVATE))

    /** The launcher's own version, for the report's environment section. */
    @Suppress("DEPRECATION")
    private fun installedVersionName(): String = runCatching {
        packageManager.getPackageInfo(packageName, 0).versionName ?: ""
    }.getOrDefault("")

    private fun attachTouchBoard() {
        val root = SDLActivity.mLayout ?: return
        val prefs = getSharedPreferences(TouchPreferences.FILE, MODE_PRIVATE)
        val board = RustTouchBoard(
            this,
            engine,
            handedness(),
            buttonSize = TouchPreferences.buttonSize(prefs),
            buttonOpacity = TouchPreferences.buttonOpacity(prefs),
            joystickDeadZone = TouchPreferences.joystickDeadZone(prefs),
            controlMethod = TouchPreferences.controlMethod(prefs),
            arrowPadSide = TouchPreferences.arrowPadSide(prefs),
        )
        board.id = View.generateViewId()
        root.addView(
            board,
            RelativeLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        )
    }

    private fun handedness(): TouchBoard.Handedness {
        val stored = getSharedPreferences(TouchPreferences.FILE, MODE_PRIVATE)
            .getString(TouchPreferences.HANDEDNESS, null)
        return if (TouchPreferences.isLeftHanded(stored)) {
            TouchBoard.Handedness.LEFT
        } else {
            TouchBoard.Handedness.RIGHT
        }
    }

    private fun reportFailure(reason: String) {
        startActivity(
            Intent(this, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                .putExtra(MainActivity.EXTRA_LAUNCH_FAILURE_TITLE, engine.title)
                .putExtra(MainActivity.EXTRA_LAUNCH_FAILURE_REASON, reason)
        )
        finish()
    }

    override fun onPause() {
        releaseTouchKeys()
        super.onPause()
    }

    private fun releaseTouchKeys() {
        val root = SDLActivity.mLayout ?: return
        for (index in 0 until root.childCount) {
            (root.getChildAt(index) as? TouchBoardView)?.releaseAll()
        }
    }

    companion object {
        const val EXTRA_ENGINE = "org.touhou.android.extra.RUST_ENGINE"

        /** Set for a Developer Mode inspection: describe the import, start no game. */
        const val EXTRA_INSPECT = "org.touhou.android.extra.RUST_INSPECT"

        /** The intent that starts [engine], or null when this build lacks it. */
        fun intentFor(context: Context, engine: RustEngine): Intent? {
            if (!engine.isBundled(context)) return null
            return Intent(context, RustEngineActivity::class.java)
                .putExtra(EXTRA_ENGINE, engine.id)
        }

        /**
         * The intent that inspects [engine], or null when this build lacks the engine.
         *
         * The Developer Mode check is repeated by [GameInspection.intentFor] and again in
         * [onCreate]; this function is not the gate, it is the plumbing.
         */
        fun intentForInspection(context: Context, engine: RustEngine): Intent? =
            intentFor(context, engine)?.putExtra(EXTRA_INSPECT, true)
    }
}
