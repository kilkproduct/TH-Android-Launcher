package org.touhou.android

/**
 * TH09.5 (Shoot the Bullet) native library and lifecycle calls.
 *
 * The game is shipped as a native SDL2 library, so there is no JVM game code to
 * load: [loadEngine] only confirms the binary is present. The real work happens
 * through [beginSession], which lets the engine restore its own state, and
 * [endSession], which writes the engine's own log before the process dies.
 *
 * Every symbol comes from the TH09.5 backend (`th095_stub.cpp` for the
 * no-engine build, `th095_android_main.cpp` for a build with the engine).
 * An [UnsatisfiedLinkError] from any of them means the binary is missing or was
 * built without that symbol, so the activity surfaces it instead of crashing.
 */
object Th095Native {
    init {
        // The launcher ships three SDL libraries plus one stub, and the stub
        // stays present in every build (decision recorded in 19be378). Games
        // that run their own SDL must still load SDL2 first, so this list is
        // ordered and must not be trimmed here.
        System.loadLibrary("SDL2")
        System.loadLibrary("SDL2_image")
        System.loadLibrary("SDL2_ttf")
        // Deliberately last: the SDL libraries above must be resolved before
        // the game library's JNI_OnLoad runs.
        System.loadLibrary("th095")
    }

    /** Confirms the engine binary is present; returns [loadError] when it is not. */
    fun loadEngine(): String? = loadError

    /**
     * True when the build carries the TH09.5 engine.
     *
     * Always true for a normal build: `th095_stub.cpp` answers false so the
     * launcher can explain what a no-engine build is, and the engine binary
     * answers true. Either way the JNI symbol exists.
     */
    external fun engineBundled(): Boolean

    /**
     * Hands the game its storage: one root containing th095.dat, thbgm.dat and
     * the game's own config, score and replay files.
     *
     * The engine resolves every archive from this directory (the launcher sets
     * TH095_DATA_DIR to the same path before start).
     */
    external fun setStoragePaths(dataRoot: String)

    /** Asks the engine to restore its own state after an activity restart. */
    external fun beginSession()

    /** Writes the engine's own log to the report directory; safe to call twice. */
    external fun endSession()

    /** The engine's launch-failure reason, or "" when the start succeeded. */
    external fun lastLaunchFailure(): String

    /** The engine's fatal-error text, or "" when none was recorded. */
    external fun lastFatalMessage(): String

    /** The last launch stage the native host reached, or "" when it never started. */
    external fun lastLaunchStage(): String

    /**
     * Records a launch checkpoint on the native side: mirrors it into the
     * game's stage trail (modern-stage.txt) so a native death still reports
     * how far the launch got. Safe before storage is set; the trail flushes
     * once [setStoragePaths] lands.
     */
    external fun setLaunchStage(stage: String)

    /**
     * Pauses or resumes the backend's audio device when the activity loses or
     * regains the foreground. No-op when audio is not open (before the first
     * frame, or after a fatal exit).
     */
    external fun setAudioSuspended(suspended: Boolean)

    private val loadError: String? = runCatching {
        // Touch the class once so a missing symbol is reported here, with the
        // library named, rather than as an UnsatisfiedLinkError from the first
        // call into it.
        engineBundled()
        null
    }.getOrElse { "TH09.5 native library unavailable: ${it.message}" }
}
