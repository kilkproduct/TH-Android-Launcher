package org.touhou.android

/** JNI surface of the real TH06 engine (libmain.so, built from the pinned GPL-3.0 fork). */
internal object Th06Native {
    init { System.loadLibrary("th06main") }

    /**
     * Points the engine's Android storage adapter at the imported data and the
     * private save directory. Must be called before the engine's main() runs,
     * which SDLActivity does on its own thread, so this is invoked from
     * [Th06GameActivity.onCreate] before the SDL thread starts.
     */
    external fun setStoragePaths(dataRoot: String, saveRoot: String)

    /**
     * The first required game file that failed to open this launch, or an empty
     * string. The engine returns from main() when it cannot start, which closes
     * the activity with no explanation on screen.
     */
    external fun lastLaunchFailure(): String

    /**
     * The engine's own fatal message for this launch, or an empty string. Covers
     * failures that are not a missing file — no usable GL context, a corrupt
     * config, the font failing to open — which would otherwise close the activity
     * with nothing on screen to explain why.
     */
    external fun lastFatalMessage(): String

    /**
     * Marks the session as starting, so a native crash is attributed to this
     * launch. Installed together with the crash handlers by
     * [setStoragePaths].
     */
    external fun beginSession()

    /** Marks the session as ended cleanly, so no crash is inferred from it. */
    external fun endSession()
}
