package org.touhou.android

/**
 * JNI surface of the real TH06 engine (libth06main.so, built from the pinned
 * GPL-3.0 fork).
 *
 * The functions declared here are *not* implemented in libth06main.so: they live
 * in `libth06_validation.so`, which also holds the storage adapter's entry point
 * and the crash handlers. Loading only libth06main.so therefore found the library
 * but not the symbols, and every call threw UnsatisfiedLinkError before the
 * engine started.
 *
 * Both libraries are loaded, and the order is the load-bearing part:
 *
 *  - `th06_validation` first, because it is the one that defines the functions
 *    this object declares. It depends on th06main, so loading it also brings the
 *    engine's own library in;
 *  - `th06main` second and explicitly, so that a build which ever stops linking
 *    th06_validation against it still fails here, by name, rather than somewhere
 *    inside the engine.
 *
 * There is exactly one SDL2 per process: th06main links it, th06_validation
 * reaches it through th06main, and nothing here loads a second copy.
 */
internal object Th06Native {
    init { load() }

    /**
     * Loads the two libraries, once.
     *
     * Called explicitly from [Th06GameActivity.onCreate] as well as from the
     * initialiser: relying on the initialiser alone works, but only because nothing
     * touches this object before the first `external` call, which is a property no
     * reader can see and no test can catch. Naming the order here makes it the
     * thing the launch does first.
     */
    fun load() = Libraries.ensure()

    /**
     * Points the engine's Android storage adapter at the imported data and the
     * private save directory. Must be called before the engine's main() runs,
     * which SDLActivity does on its own thread, so this is invoked from
     * [Th06GameActivity.onCreate] before the SDL thread starts.
     */
    external fun setStoragePaths(dataRoot: String, saveRoot: String, overlayRoot: String)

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
     * Records that the player has touched the screen, once.
     *
     * The engine's title screen starts its attract demo after twelve seconds with no
     * input at all. On a phone a player reading the menu produces exactly that, so the
     * demo could take the screen before they had chosen anything. After the first touch
     * the engine skips the demo entirely and waits for them.
     */
    external fun noteTouch()

    /**
     * The direction the on-screen stick is asking the player to walk in, or a
     * zero-length vector to stand still.
     *
     * TH06 moves on eight button combinations, so the board's stick could only ever
     * give eight directions. This carries a real one: x to the right, y down, length
     * the fraction of the game's own top speed. The engine patch multiplies its own
     * speed table by it, so a half-pushed stick walks at half speed.
     */
    external fun setTouchVector(x: Float, y: Float)

    /** True while TH06's in-game pause or retry menu is active on screen. */
    external fun isInPauseMenu(): Boolean


    /**
     * Marks the session as starting, so a native crash is attributed to this
     * launch. Installed together with the crash handlers by
     * [setStoragePaths].
     */
    external fun beginSession()

    /** Marks the session as ended cleanly, so no crash is inferred from it. */
    external fun endSession()

    /**
     * The one place that decides which library is loaded, and in what order.
     *
     * Loading is idempotent, so both the initialiser and the activity can call it.
     */
    private object Libraries {
        @Volatile
        private var loaded = false

        fun ensure() {
            if (loaded) return
            synchronized(this) {
                if (loaded) return
                System.loadLibrary("th06_validation")
                System.loadLibrary("th06main")
                loaded = true
            }
        }
    }
}
