package org.touhou.android

import android.content.Intent
import android.view.View
import android.view.ViewGroup
import android.widget.RelativeLayout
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

    private val saveRoot: File by lazy { GameStorage.savesDir(this, "th06") }

    override fun onCreate(savedInstanceState: android.os.Bundle?) {
        // The libraries that implement Th06Native are loaded here, first, rather
        // than left to the object's initialiser: an UnsatisfiedLinkError on the
        // first call is reported by the platform as a bare "no implementation"
        // that says nothing about which library was missing.
        //
        // prepare() only *decides*; it reports nothing. super.onCreate() is not
        // optional -- Android throws SuperNotCalledException, another crash on the
        // very screen that exists to report crashes, if it is skipped -- so it is
        // reached on every path, and the decision is acted on after it.
        val failure = prepare()
        super.onCreate(savedInstanceState)
        if (failure != null) {
            // Order matters. SDL's flag decides whether super.onCreate() shows its
            // own "SDL Error" dialog, and it is cleared again when the libraries
            // load, so setting it before super would achieve nothing. Setting it
            // here still stops the engine, because the engine is not started from
            // onCreate: it starts from surfaceChanged/onWindowFocusChanged, and
            // every one of those checks this flag before touching native code.
            SDLActivity.mBrokenLibraries = true
            reportLaunchFailure(failure)
            return
        }
        goFullscreen()
        attachTouchBoard()
    }

    /**
     * Gives the game the whole screen.
     *
     * This is not only cosmetic. SDL sizes its surface to the display, and the engine
     * letterboxes its fixed 640x480 drawing area inside whatever it is given, so
     * every pixel the system bars take is a pixel the game has to shrink into. On a
     * phone that had the bars showing, the game was drawn in the corner of a smaller
     * area than it needed.
     *
     * Done through SDL's own window-style message rather than the window flags
     * directly, so SDL's `mFullscreenModeActive` bookkeeping stays correct and it
     * keeps re-hiding the bars when the system shows them again.
     */
    private fun goFullscreen() {
        runCatching { SDLActivity.setWindowStyle(true) }
    }

    /**
     * Puts the on-screen controls over SDL's surface.
     *
     * SDL builds its own `RelativeLayout` and puts the surface in it; adding the
     * board to that same layout after `super.onCreate` is the only way to layer a
     * view over a `SurfaceView` without replacing SDL's composition. The engine has
     * no touch handling of its own (its `Controller::GetInput` polls a keyboard and a
     * gamepad), so without this board a phone can reach the title screen and no
     * further: the attract demo plays and Play never starts a game.
     */
    private fun attachTouchBoard() {
        val root = SDLActivity.mLayout ?: return
        val prefs = getSharedPreferences(TouchPreferences.FILE, MODE_PRIVATE)
        val board = Th06TouchBoard(
            this,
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

    /**
     * Which side the buttons go on, from the launcher's settings.
     *
     * Read here rather than passed in through an Intent: the setting is a preference
     * about this player, not about a particular launch, so reading it keeps the launch
     * path free of an argument that could disagree with the setting.
     */
    private fun handedness(): TouchBoard.Handedness {
        val stored = getSharedPreferences(TouchPreferences.FILE, MODE_PRIVATE)
            .getString(TouchPreferences.HANDEDNESS, null)
        return if (TouchPreferences.isLeftHanded(stored)) {
            TouchBoard.Handedness.LEFT
        } else {
            TouchBoard.Handedness.RIGHT
        }
    }

    /** Issue #17: GPU / power mode from launcher settings. 0=performance, 1=balanced, 2=power saver. */
    private fun gpuMode(): Int {
        val prefs = getSharedPreferences(TouchPreferences.FILE, MODE_PRIVATE)
        return when (TouchPreferences.gpuMode(prefs)) {
            TouchPreferences.GPU_MODE_POWER_SAVER -> 2
            TouchPreferences.GPU_MODE_BALANCED -> 1
            else -> 0
        }
    }

    /**
     * Everything that must be true before SDLActivity starts the engine's `main()`.
     *
     * Returns null when this launch can proceed, or the sentence to show the player
     * when it cannot. It reports nothing itself: [onCreate] has to run its
     * superclass first, and that ordering is what keeps a failure from becoming
     * either a second crash or a second, worse message.
     *
     * Every step that can fail natively is wrapped, because an `UnsatisfiedLinkError`
     * is an `Error` rather than an exception: unhandled, it ends the process and the
     * player sees Play close with nothing on screen. Both reported crashes looked
     * exactly like that from the phone.
     */
    private fun prepare(): String? {
        val loadFailure = runCatching { Th06Native.load() }.exceptionOrNull()
        if (loadFailure != null) {
            return describe("Its native libraries could not be loaded", loadFailure)
        }
        // Storage roots must be known before the engine's main() opens any file.
        runCatching { saveRoot.mkdirs() }
        // The font the engine opens is a file in its own directory, and the engine
        // cannot start without one. Two sources, in order of preference:
        //
        //  - the app's copy, which is a font the player installed and therefore
        //    their choice;
        //  - the font shipped in the APK, so a game never fails for want of a file
        //    the app already contains.
        //
        // Both are no-ops when a font is already there, and this is the last moment
        // it can be fixed without a restart.
        val fontFailure = runCatching {
            FontStore.installInto("th06", filesDir)
            BundledFont.installInto("th06", BundledFont.TH06_NAME, assets, filesDir)
        }.exceptionOrNull()
        if (fontFailure != null) {
            return describe("Its font could not be installed", fontFailure)
        }
        val storageFailure = runCatching {
            Th06Native.setStoragePaths(
                File(filesDir, Th06LaunchConfig.DATA_RELATIVE_DIR).absolutePath,
                saveRoot.absolutePath,
                GameStorage.languagesDir(this, "th06").absolutePath
            )
        }.exceptionOrNull()
        if (storageFailure != null) {
            return describe("The engine's storage could not be prepared", storageFailure)
        }
        // Marks this launch as starting. The handler installed above records a
        // crash against it, which is the only way a native stop reaches the
        // launcher: the process is gone before onDestroy can report anything.
        runCatching { Th06Native.beginSession() }
        return null
    }

    /** One sentence naming [what] failed, followed by the technical detail. */
    private fun describe(what: String, failure: Throwable): String =
        "$what: ${failure.message ?: failure.javaClass.name}"

    override fun getLibraries(): Array<String> = arrayOf("SDL2", "SDL2_image", "SDL2_ttf", "th06main")

    /**
     * Says why the engine never started, then hands back to the launcher.
     *
     * Without this the process simply ends and the player sees Play close with
     * nothing on screen — the failure this whole screen exists to prevent. Every
     * way out of [onCreate] goes through here, so no way out is silent.
     */
    private fun reportLaunchFailure(reason: String) {
        failureReported = true
        startActivity(
            Intent(this, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                .putExtra(MainActivity.EXTRA_LAUNCH_FAILURE_TITLE, "TH06")
                .putExtra(MainActivity.EXTRA_LAUNCH_FAILURE_REASON, reason)
        )
        finish()
    }

    /**
     * True once this instance has reported a reason for not starting.
     *
     * `onCreate` returns early when the libraries will not load, and `onDestroy`
     * runs regardless. Reporting from both would show two different accounts of one
     * failure, so the first report wins.
     */
    private var failureReported = false

    override fun onPause() {
        // A finger down when the app goes away would otherwise leave that key held
        // in SDL's keyboard state, and the engine would come back to a game where the
        // player is still shooting.
        releaseTouchKeys()
        super.onPause()
    }

    private fun releaseTouchKeys() {
        val root = SDLActivity.mLayout ?: return
        for (index in 0 until root.childCount) {
            (root.getChildAt(index) as? TouchBoardView)?.releaseAll()
        }
    }

    /**
     * The engine returns from `main()` when it cannot start — a missing archive,
     * a corrupt config, no usable GL context, the font failing to open — and
     * SDLActivity then finishes this activity. To the player that is "Play just
     * closes".
     *
     * Two sources of truth are checked, in order of specificity:
     *  - the storage adapter knows exactly which required file failed to open;
     *  - the engine's own Fatal() message explains everything else.
     * Music and sound effects never set either, because they are optional: their
     * absence must not be reported as a failure to start.
     */
    override fun onDestroy() {
        // Reached when the engine returned from main() and when the player left
        // normally; either way this launch ended, so it is no longer a candidate
        // for "crashed while starting".
        if (failureReported) {
            super.onDestroy()
            return
        }
        runCatching { Th06Native.endSession() }
        super.onDestroy()
        val missing = runCatching { Th06Native.lastLaunchFailure() }.getOrDefault("")
        // The engine never returns from a healthy session, so anything recorded
        // here happened on the way in.
        val fatal = runCatching { Th06Native.lastFatalMessage() }.getOrDefault("")
        if (missing.isEmpty() && fatal.isEmpty()) return
        failureReported = true
        val reason = when {
            missing.isNotEmpty() -> "The engine needed $missing but could not open it. Re-import that file."
            else -> "The engine could not start. It reported: $fatal"
        }
        startActivity(
            Intent(this, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                .putExtra(MainActivity.EXTRA_LAUNCH_FAILURE_TITLE, "TH06")
                .putExtra(MainActivity.EXTRA_LAUNCH_FAILURE_REASON, reason)
                .putExtra(MainActivity.EXTRA_LAUNCH_FAILURE_LOG, File(saveRoot, "log.txt").absolutePath)
        )
    }
}
