package org.touhou.android

import java.io.File

/**
 * Validation of an imported or staged TH07.5 directory (`filesDir/games/th075`).
 *
 * TH07.5 requires the user's own game data (Issue #22). The engine reads its
 * archives from the imported directory; this validation only checks that a
 * directory exists and contains at least one plausible data file, since the
 * exact archive names depend on the upstream build the user imported.
 */
internal object Th075InstallValidation {
    sealed class Outcome {
        data object Ready : Outcome()
        data class Rejected(val reason: String) : Outcome()
    }

    fun inspect(directory: File): Outcome {
        if (!directory.isDirectory) {
            return Outcome.Rejected(
                "No TH07.5 game data is installed yet. Pick the folder containing your " +
                    "Touhou 07.5 game files to import."
            )
        }

        // Any regular file in the directory counts as a candidate; the engine
        // will reject it with a clearer message if it is not an archive.
        val hasAnyFile = directory.listFiles()?.any { it.isFile } == true
        if (!hasAnyFile) {
            return Outcome.Rejected(
                "That folder contains no files. Pick the folder with your Touhou 07.5 game data."
            )
        }
        return Outcome.Ready
    }
}

/**
 * Storage path conventions and error handoff for Touhou 07.5 (`:th075`).
 */
internal object Th075LaunchConfig {
    /** Storage slug - the directory import and launch use, never the title. */
    const val SLUG = "th075"
    const val DATA_RELATIVE_DIR = "games/$SLUG"
    const val SAVE_RELATIVE_DIR = "saves/$SLUG"
    const val LAST_ERROR_FILE = "last_error.txt"

    fun consumeLastError(saveDir: File): String? {
        val file = File(saveDir, LAST_ERROR_FILE)
        if (!file.isFile) return null
        val text = runCatching { file.readText().trim() }.getOrNull()
        runCatching { file.delete() }
        return text?.takeIf { it.isNotEmpty() }
    }

    fun headline(errorText: String): String =
        errorText.lineSequence()
            .map { it.trim() }
            .firstOrNull { it.isNotEmpty() }
            ?.take(220)
            ?: "TH07.5 stopped unexpectedly."
}
