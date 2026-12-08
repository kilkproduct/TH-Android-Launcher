package org.touhou.android

/**
 * JNI surface of the TH07.5 engine (libth075.so, built from the pinned
 * Goan114/th075 engine for Android with SDL2 + OpenGL ES 3).
 *
 * Functions live in libth075.so (built by th075_engine.cmake) and in the SDL2
 * glue it links against. Both libraries are loaded here:
 *
 *  - SDL2 first, because th075 links it and reaches its symbols through it;
 *  - th075 second, so the JNI exports this object declares resolve.
 *
 * There is exactly one SDL2 per process.
 */
internal object Th075Native {
    init { load() }

    fun load() = Libraries.ensure()

    /** Points the engine's storage adapter at the imported data and save roots. */
    external fun setStoragePaths(dataRoot: String, saveRoot: String)

    /** The first required game file that failed to open this launch, or empty. */
    external fun lastLaunchFailure(): String

    /** The engine's own fatal message for this launch, or empty. */
    external fun lastFatalMessage(): String

    /** The direction the on-screen stick is asking for (x right, y down, length = speed fraction). */
    external fun setTouchVector(x: Float, y: Float)

    /** Issue #17: GPU / power mode. 0=performance, 1=balanced, 2=power saver. */
    external fun setGpuMode(mode: Int)

    /** True while TH07.5's in-game pause menu is active on screen. */
    external fun isInPauseMenu(): Boolean

    /** Marks the session as starting, so a native crash is attributed to this launch. */
    external fun beginSession()

    /** Marks the session as ended cleanly, so no crash is inferred from it. */
    external fun endSession()

    private object Libraries {
        @Volatile
        private var loaded = false

        fun ensure() {
            if (loaded) return
            synchronized(this) {
                if (loaded) return
                System.loadLibrary("SDL2")
                System.loadLibrary("th075")
                loaded = true
            }
        }
    }
}
