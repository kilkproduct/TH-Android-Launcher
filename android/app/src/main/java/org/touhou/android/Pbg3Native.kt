package org.touhou.android

internal object Pbg3Native {
    init { System.loadLibrary("th06_validation") }
    external fun hasVersionEntry(archivePath: String): Boolean
}
