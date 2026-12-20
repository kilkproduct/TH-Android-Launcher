package org.touhou.android

import android.content.Intent
import android.view.View
import android.view.ViewGroup
import android.widget.RelativeLayout
import java.io.File
import org.libsdl.app.sdl2.SDLActivity

/**
 * Launches Touhou 07.5: Immaterial and Missing Power (Issue #22).
 *
 * The engine is saekaze/th075-switch (CC0-1.0, vendored as th075-upstream/)
 * built for Android ARM64-v8a with SDL2 + OpenGL ES 3, driven by
 * [th075_android_main.cpp] and [th075_engine_shim.cpp].
 * The user must import their own TH07.5 game data via the launcher's folder
 * picker; the APK ships no Touhou copyrighted assets.
 *
 * Wires Issue #17 GPU/power mode, Issue #20 touch control options, and the
 * debt-based 60 Hz frame pacing in th075_android_main.cpp.
 */
class Th075GameActivity : SDLActivity() {

    private val saveRoot: File by lazy { File(filesDir, "saves/th075") }

    override fun onCreate(savedInstanceState: android.os.Bundle?) {
        val failure = prepare()
        super.onCreate(savedInstanceState)
        if (failure != null) {
            SDLActivity.mBrokenLibraries = true
            reportLaunchFailure(failure)
            return
        }
        goFullscreen()
        attachTouchBoard()
    }

    private fun goFullscreen() {
        runCatching { SDLActivity.setWindowStyle(true) }
    }

    private fun attachTouchBoard() {
        val root = SDLActivity.mLayout ?: return
        val prefs = getSharedPreferences(TouchPreferences.FILE, MODE_PRIVATE)
        val board = Th075TouchBoard(
            this,
            handedness(),
            buttonSize = TouchPreferences.buttonSize(prefs),
            buttonOpacity = TouchPreferences.buttonOpacity(prefs),
            joystickDeadZone = TouchPreferences.joystickDeadZone(prefs),
            controlMethod = TouchPreferences.controlMethod(prefs),
            // The pad is a movement control, so it follows its own setting rather than
            // the buttons: "arrow keys on the left or right" is the choice, and unset
            // means the side the buttons are not on.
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

    /** Issue #17: GPU / power mode from launcher settings. 0=performance, 1=balanced, 2=power saver. */
    private fun gpuMode(): Int {
        val prefs = getSharedPreferences(TouchPreferences.FILE, MODE_PRIVATE)
        return when (TouchPreferences.gpuMode(prefs)) {
            TouchPreferences.GPU_MODE_POWER_SAVER -> 2
            TouchPreferences.GPU_MODE_BALANCED -> 1
            else -> 0
        }
    }

    private fun prepare(): String? {
        val loadFailure = runCatching { Th075Native.load() }.exceptionOrNull()
        if (loadFailure != null) {
            return describe("Its native libraries could not be loaded", loadFailure)
        }
        // A build without the engine still ships libth075.so — the stub — and the
        // stub has no SDL_main. Letting SDL start on it aborted the process the
        // moment Play was pressed, which is the "TH07.5 crashes on launch" report.
        // Ask the library what it is, and stop here with a reason if it is not the
        // engine: the imported files stay imported, and the launcher says why.
        val engineBundled = runCatching { Th075Native.engineBundled() }.getOrDefault(false)
        if (!engineBundled) {
            return "This build carries no TH07.5 engine, so there is nothing to start. Your imported " +
                "files are kept; playing TH07.5 needs a build with the engine in it."
        }
        runCatching { saveRoot.mkdirs() }

        // Storage roots must be known before the engine opens any file.
        val storageFailure = runCatching {
            Th075Native.setStoragePaths(
                File(filesDir, "games/th075").absolutePath,
                saveRoot.absolutePath
            )
        }.exceptionOrNull()
        if (storageFailure != null) {
            return describe("The engine's storage could not be prepared", storageFailure)
        }

        // Issue #17: Apply GPU / power mode before the engine starts.
        // Issue #23: 2x render density only for an explicit Performance choice
        // (gpu_mode pref present) - the default GPU mode is Performance, so
        // reading it alone forced 2x on installs that never touched the
        // setting, the Mali-G615 stutter class Th20GameActivity fixed.
        val prefs = getSharedPreferences(TouchPreferences.FILE, MODE_PRIVATE)
        val gpuMode = if (prefs.contains(TouchPreferences.GPU_MODE)) gpuMode() else 1
        runCatching { Th075Native.setGpuMode(gpuMode) }

        runCatching { Th075Native.beginSession() }
        return null
    }

    private fun describe(what: String, failure: Throwable): String =
        "$what: ${failure.message ?: failure.javaClass.name}"

    override fun getLibraries(): Array<String> = arrayOf("SDL2", "th075")

    private fun reportLaunchFailure(reason: String) {
        startActivity(
            Intent(this, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                .putExtra(MainActivity.EXTRA_LAUNCH_FAILURE_TITLE, "TH07.5")
                .putExtra(MainActivity.EXTRA_LAUNCH_FAILURE_REASON, reason)
                .putExtra(MainActivity.EXTRA_LAUNCH_FAILURE_SLUG, Th075LaunchConfig.SLUG)
        )
        finish()
    }

    private var failureReported = false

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

    override fun onDestroy() {
        if (failureReported) {
            super.onDestroy()
            return
        }
        runCatching { Th075Native.endSession() }
        super.onDestroy()
        val missing = runCatching { Th075Native.lastLaunchFailure() }.getOrDefault("")
        val fatal = runCatching { Th075Native.lastFatalMessage() }.getOrDefault("")
        if (missing.isEmpty() && fatal.isEmpty()) return
        failureReported = true
        val reason = when {
            missing.isNotEmpty() -> "The engine needed $missing but could not open it. Re-import that file."
            else -> "The engine could not start. It reported: $fatal"
        }
        startActivity(
            Intent(this, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                .putExtra(MainActivity.EXTRA_LAUNCH_FAILURE_TITLE, "TH07.5")
                .putExtra(MainActivity.EXTRA_LAUNCH_FAILURE_REASON, reason)
                .putExtra(MainActivity.EXTRA_LAUNCH_FAILURE_SLUG, Th075LaunchConfig.SLUG)
        )
    }
}
