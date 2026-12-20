package org.touhou.android

import java.io.File

/** The paths the TH09.5 launcher activity and engine both use. */
object Th095LaunchConfig {
    /** Storage root for imported TH09.5 files, relative to the app's files dir. */
    const val DATA_RELATIVE_DIR = "games/th095"

    /**
     * Storage slug for launch reports.
     *
     * The slug is not the title: TH09.5 imports into games/th095, while
     * title.lowercase() would say games/th09.5.
     */
    const val SLUG = "th095"
}

/**
 * Checks the imported TH09.5 files before the launcher starts the engine.
 *
 * The upstream engine is explicit about the game files it needs (README, "Game
 * files"): `th095.dat` and `thbgm.dat`, both supplied by the player from their
 * own copy of the game. The launcher refuses to start without them so the
 * failure is a readable message here rather than a silent exit in the engine.
 *
 * This class must not reference [Th095Native]: it runs before the activity
 * starts the engine, and a missing symbol here would turn a clear error into a
 * crash.
 */
object Th095InstallValidation {
    sealed interface Outcome {
        data class Accepted(val reason: String) : Outcome
        data class Rejected(val reason: String) : Outcome
    }

    /** The files the engine opens by name from the game directory. */
    private val REQUIRED = listOf("th095.dat", "thbgm.dat")

    /** Reports whether [dataDir] holds the files the engine needs. */
    fun inspect(dataDir: File): Outcome {
        if (!dataDir.isDirectory) {
            return Outcome.Rejected(
                "TH09.5 game files are missing. Import them from the launcher's " +
                    "Import screen, then try again."
            )
        }
        val missing = REQUIRED.filter { name ->
            val file = File(dataDir, name)
            !file.isFile || file.length() == 0L
        }
        if (missing.isEmpty()) {
            return Outcome.Accepted(
                "Required TH09.5 files are present: " + REQUIRED.joinToString()
            )
        }
        val listed = missing.joinToString(" and ")
        return Outcome.Rejected(
            "TH09.5 needs $listed from your own copy of the game. Use the " +
                "launcher's Import screen to pick the folder that contains " +
                "${if (missing.size > 1) "them" else "it"}, then try again."
        )
    }
}
