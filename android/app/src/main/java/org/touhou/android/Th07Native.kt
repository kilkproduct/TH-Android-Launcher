package org.touhou.android

internal object Th07Native {
    init { System.loadLibrary("th06_validation") }
    external fun hasSupportedGameVersion(path: String): Boolean
}
