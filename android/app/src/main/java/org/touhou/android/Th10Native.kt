package org.touhou.android

/** Native THA1 / ZWAV archive validation bridge for TH10 (`libth06_validation.so`). */
internal object Th10Native {
    private val loaded: Boolean = runCatching {
        System.loadLibrary("th06_validation")
        true
    }.getOrDefault(false)

    fun isAvailable(): Boolean = loaded

    /** True when [path] is a readable TH10 THA1 archive (`th10.dat`). */
    external fun isValidContentArchive(path: String): Boolean

    /** True when [path] has a valid TH10 ZWAV BGM header (`thbgm.dat`). */
    external fun isValidBgmArchive(path: String): Boolean
}
