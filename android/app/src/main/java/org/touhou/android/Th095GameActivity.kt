package org.touhou.android

import android.content.Intent
import android.view.View
import android.view.ViewGroup
import android.widget.RelativeLayout
import java.io.File
import org.libsdl.app.sdl2.SDLActivity

/**
 * Launches Touhou 09.5: Shoot the Bullet.
 *
 * The engine is N0zoM1z0/th095 (MIT, fetched as th095-upstream/) built for
 * Android arm64-v8a and armeabi-v7a with SDL2 + OpenGL ES 2, driven by
 * [th095_android_main.cpp] on top of the launcher's staged backend.
 * The user must import their own TH09.5 game files (th095.dat + thbgm.dat)
 * via the launcher's folder picker; the APK ships no Touhou copyrighted assets.
 *
 * Touch input arrives as SDL key events through [Th095TouchBoard]; the backend
 * reads the keyboard state the same way the Linux build does.
 */
class Th095GameActivity : SDLActivity() {

    override fun onCreate(savedInstanceState: android.os.Bundle?) {
        val failure = prepare()
        super.onCreate(savedInstanceState)
        markStage("activity-created")
        if (failure != null) {
            SDLActivity.mBrokenLibraries = true
            recordDiagnostic(failure, stage = "prepare")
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
        val board = Th095TouchBoard(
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

    private fun prepare(): String? {
        markStage("prepare-entered")
        // The font, before anything native starts. Every other title's activity
        // does this (TH06/TH07/TH09-TH20 install into their game directory in
        // onCreate); TH09.5 was the exception, so unless the first-launch font
        // setup happened to run after the TH09.5 folder already existed, the
        // backend's ResolveJapaneseFont found no TH08_FONT and no fontconfig
        // fallback on Android, and the engine drew no text at all. Installing
        // here is idempotent and never overwrites a player's own font.
        runCatching {
            FontStore.installInto("th095", filesDir)
            BundledFont.installInto("th095", BundledFont.TH095_NAME, assets, filesDir)
        }
        val loadFailure = runCatching { Th095Native.loadEngine() }.exceptionOrNull()
        if (loadFailure != null) {
            return describe("Its native libraries could not be loaded", loadFailure)
        }
        // A build without the engine still ships libth095.so — the stub — and the
        // stub has no SDL_main. Letting SDL start on it would abort the process the
        // moment Play was pressed. Ask the library what it is, and stop here with a
        // reason if it is not the engine: the imported files stay imported, and the
        // launcher says why.
        val engineBundled = runCatching { Th095Native.engineBundled() }.getOrDefault(false)
        if (!engineBundled) {
            return "This build carries no TH09.5 engine, so there is nothing to start. Your imported " +
                "files are kept; playing TH09.5 needs a build with the engine in it."
        }

        markStage("engine-loaded")
        // The storage root must be known before the engine opens any file: the
        // launcher sets TH095_DATA_DIR to the same path in SDL_main.
        val storageFailure = runCatching {
            Th095Native.setStoragePaths(
                File(filesDir, Th095LaunchConfig.DATA_RELATIVE_DIR).absolutePath
            )
        }.exceptionOrNull()
        if (storageFailure != null) {
            return describe("The engine's storage could not be prepared", storageFailure)
        }

        markStage("storage-ready")
        runCatching { Th095Native.beginSession() }
        markStage("session-begun")
        return null
    }

    /**
     * Developer-Mode diagnostics from inside the game process: when the
     * engine refuses or dies, leave an incident in the shared store (the
     * launcher process reads it on return). Writes nothing unless the user
     * explicitly unlocked Developer Mode, and never throws: a diagnostics
     * failure must not mask the launch failure itself.
     */
    private fun recordDiagnostic(reason: String, stage: String) {
        runCatching {
            val prefs = getSharedPreferences(TouchPreferences.FILE, MODE_PRIVATE)
            if (!TouchPreferences.isDeveloperMode(prefs)) return
            val (category, confidence) = IncidentClassifier.fromLaunchFailure(reason)
            DiagnosticStore(File(filesDir, "diagnostics")).record(
                DiagnosticIncident(
                    id = DiagnosticIncident.newId(),
                    timestampMs = System.currentTimeMillis(),
                    category = category,
                    confidence = confidence,
                    summary = reason.take(300),
                    message = reason,
                    launchStage = stage,
                    gameId = "th095",
                    gameTitle = "TH09.5",
                    engineId = "th095-sdl2",
                    gameLanguage = TouchPreferences.translationLanguage(prefs),
                )
            )
        }
    }

    /**
     * Launch checkpoint for the watchdog: persists the stage into the
     * pending marker (shared store, same process) and mirrors it into the
     * native stage trail. Developer-Mode gated like [recordDiagnostic];
     * never throws.
     */
    private fun markStage(stage: String) {
        runCatching {
            val prefs = getSharedPreferences(TouchPreferences.FILE, MODE_PRIVATE)
            if (!TouchPreferences.isDeveloperMode(prefs)) return
            DiagnosticStore(File(filesDir, "diagnostics")).updatePendingStage(stage)
            Th095Native.setLaunchStage(stage)
        }
    }

    private fun describe(what: String, failure: Throwable): String =
        "$what: ${failure.message ?: failure.javaClass.name}"

    override fun getLibraries(): Array<String> =
        arrayOf("SDL2", "SDL2_image", "SDL2_ttf", "th095")

    private fun reportLaunchFailure(reason: String) {
        startActivity(
            Intent(this, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                .putExtra(MainActivity.EXTRA_LAUNCH_FAILURE_TITLE, "TH09.5")
                .putExtra(MainActivity.EXTRA_LAUNCH_FAILURE_REASON, reason)
                .putExtra(MainActivity.EXTRA_LAUNCH_FAILURE_SLUG, Th095LaunchConfig.SLUG)
        )
        finish()
    }

    private var failureReported = false

    override fun onPause() {
        releaseTouchKeys()
        // The backend owns the audio device; pause it with the activity so no BGM
        // keeps playing while the launcher is in the foreground.
        runCatching { Th095Native.setAudioSuspended(true) }
        super.onPause()
    }

    override fun onResume() {
        super.onResume()
        markStage("activity-resumed")
        runCatching { Th095Native.setAudioSuspended(false) }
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
        // The stage first, before the session ends: it is the evidence for a
        // silent early exit, and once the session is over the trail belongs to
        // the next launch.
        val stage = runCatching { Th095Native.lastLaunchStage() }.getOrDefault("")
        val missing = runCatching { Th095Native.lastLaunchFailure() }.getOrDefault("")
        val fatal = runCatching { Th095Native.lastFatalMessage() }.getOrDefault("")
        runCatching { Th095Native.endSession() }
        super.onDestroy()
        if (missing.isEmpty() && fatal.isEmpty()) return
        failureReported = true
        val reason = when {
            missing.isNotEmpty() -> "The engine needed $missing but could not open it. Re-import that file."
            else -> "The engine could not start. It reported: $fatal"
        }
        recordDiagnostic(reason, stage.ifBlank { "engine-exit" })
        startActivity(
            Intent(this, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                .putExtra(MainActivity.EXTRA_LAUNCH_FAILURE_TITLE, "TH09.5")
                .putExtra(MainActivity.EXTRA_LAUNCH_FAILURE_REASON, reason)
                .putExtra(MainActivity.EXTRA_LAUNCH_FAILURE_SLUG, Th095LaunchConfig.SLUG)
        )
    }
}
