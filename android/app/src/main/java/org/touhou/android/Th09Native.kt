package org.touhou.android

/** Native PBGZ / ZWAV archive validation bridge for TH09 (`libth06_validation.so`). */
internal object Th09Native {
    private val loaded: Boolean = runCatching {
        System.loadLibrary("th06_validation")
        true
    }.getOrDefault(false)

    fun isAvailable(): Boolean = loaded

    /** True when [path] is a readable TH09 PBGZ archive (`th09.dat`). */
    external fun isValidContentArchive(path: String): Boolean

    /** True when [path] has a valid TH09 ZWAV BGM header (`thbgm.dat`). */
    external fun isValidBgmArchive(path: String): Boolean
}
