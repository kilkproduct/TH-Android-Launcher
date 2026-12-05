package org.touhou.android

/** Native THA1 / ZWAV archive validation bridge for TH13 (`libth06_validation.so`). */
internal object Th13Native {
    private val loaded: Boolean = runCatching {
        System.loadLibrary("th06_validation")
        true
    }.getOrDefault(false)

    fun isAvailable(): Boolean = loaded

    /** True when [path] is a readable TH13 THA1 content archive (`th13.dat`). */
    external fun isValidContentArchive(path: String): Boolean

    /** True when [path] has a valid ZWAV BGM header (`thbgm.dat`). */
    external fun isValidBgmArchive(path: String): Boolean
}
