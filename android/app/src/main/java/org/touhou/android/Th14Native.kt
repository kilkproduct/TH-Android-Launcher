package org.touhou.android

/**
 * JNI entry points into `libth06_validation.so` for validating Touhou 14 (THA1/ZWAV)
 * archives during folder import and before launch.
 */
internal object Th14Native {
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
