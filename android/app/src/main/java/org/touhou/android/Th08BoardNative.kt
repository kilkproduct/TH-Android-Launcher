package org.touhou.android

/**
 * JNI input bridge from the shared [TouchBoardView] overlay ([Th08TouchBoard])
 * into `libth08.so`.
 *
 * Only referenced from [Th08GameActivity] inside the isolated `:th08` process;
 * never loaded from the main launcher process.
 */
internal object Th08BoardNative {
    @Volatile
    private var loaded = false

    private fun ensureLoaded(): Boolean {
        if (loaded) return true
        return try {
            System.loadLibrary("th08")
            loaded = true
            true
        } catch (_: UnsatisfiedLinkError) {
            false
        }
    }

    fun key(androidKeyCode: Int, down: Boolean) {
        if (!ensureLoaded()) return
        runCatching { setKey(androidKeyCode, if (down) 1 else 0) }
    }

    fun stick(x: Float, y: Float) {
        if (!ensureLoaded()) return
        runCatching { setStick(x, y) }
    }

    fun clear() {
        if (!ensureLoaded()) return
        runCatching { clearInput() }
    }

    fun isInPauseMenu(): Boolean {
        if (!ensureLoaded()) return false
        return runCatching { isPauseMenu() != 0 }.getOrDefault(false)
    }

    @JvmStatic
    private external fun setKey(keyCode: Int, down: Int)

    @JvmStatic
    private external fun setStick(x: Float, y: Float)

    @JvmStatic
    private external fun clearInput()

    @JvmStatic
    private external fun isPauseMenu(): Int
}
