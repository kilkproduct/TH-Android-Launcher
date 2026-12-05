package org.touhou.android

/** Native THA1 / PE v1.00b / ZWAV archive validation bridge for TH12 (`libth06_validation.so`). */
internal object Th12Native {
    private val loaded: Boolean = runCatching {
        System.loadLibrary("th06_validation")
        true
    }.getOrDefault(false)

    fun isAvailable(): Boolean = loaded

    /** True when [path] is a readable TH12 THA1 archive (`th12.dat`). */
    external fun isValidContentArchive(path: String): Boolean

    /** True when [path] is a valid Touhou 12 v1.00b executable (`th12.exe`). */
    external fun isValidExecutable(path: String): Boolean

    /** True when [path] has a valid TH12 ZWAV BGM header (`thbgm.dat`). */
    external fun isValidBgmArchive(path: String): Boolean
}
