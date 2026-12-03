package org.touhou.android

/**
 * JNI bridge to the native TH08 archive validators in `libth06_validation.so`
 * (`pbgz_validator.cpp`).
 *
 * Kept separate from `libth08.so` so the launcher process can validate user
 * files before starting the isolated `:th08` game process.
 */
internal object Th08Native {
    private val nativeLoaded: Boolean = try {
        System.loadLibrary("th06_validation")
        true
    } catch (_: UnsatisfiedLinkError) {
        false
    }

    /** True when the native validator library is available in this runtime. */
    fun isAvailable(): Boolean = nativeLoaded

    external fun isValidContentArchive(path: String): Boolean
    external fun isValidBgmArchive(path: String): Boolean
}
