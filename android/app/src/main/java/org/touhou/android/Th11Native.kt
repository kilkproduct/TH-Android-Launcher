package org.touhou.android

/** Native THA1 / ZWAV archive validation bridge for TH11 (`libth06_validation.so`). */
internal object Th11Native {
    private val loaded: Boolean = runCatching {
        System.loadLibrary("th06_validation")
        true
    }.getOrDefault(false)

    fun isAvailable(): Boolean = loaded

    /** True when [path] is a readable TH11 THA1 archive (`th11.dat`). */
    external fun isValidContentArchive(path: String): Boolean

    /** True when [path] has a valid TH11 ZWAV BGM header (`thbgm.dat`). */
    external fun isValidBgmArchive(path: String): Boolean
}
