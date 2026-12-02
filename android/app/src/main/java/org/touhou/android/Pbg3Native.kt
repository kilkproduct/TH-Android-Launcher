package org.touhou.android

internal object Pbg3Native {
    init { System.loadLibrary("th06_validation") }
    external fun hasVersionEntry(archivePath: String): Boolean

    /**
     * Entry names from a PBG3 archive's index, or an empty array when the file is
     * not a readable archive. Used to identify an archive's role by what it
     * contains rather than by what it is called.
     */
    external fun indexEntryNames(archivePath: String): Array<String>
}
