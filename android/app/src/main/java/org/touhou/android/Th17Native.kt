package org.touhou.android

/**
 * JNI entry points into `libth06_validation.so` for validating Touhou 17 (THA1/ZWAV)
 * archives during folder import and before launch.
 */
internal object Th17Native {
    private val loaded: Boolean = run {
        try {
            System.loadLibrary("th06_validation")
            true
        } catch (_: UnsatisfiedLinkError) {
            false
        }
    }

    fun isAvailable(): Boolean = loaded

    external fun isValidContentArchive(path: String): Boolean
    external fun isValidBgmArchive(path: String): Boolean
}
