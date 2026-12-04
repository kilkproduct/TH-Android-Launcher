package org.touhou.android

import java.io.File

/**
 * Storage path conventions and crash/error handoff for TH11.
 *
 * Mirrors [Th10LaunchConfig] so the isolated `:th11` process reports startup or
 * runtime failures cleanly back to [MainActivity] through `last_error.txt`.
 */
internal object Th11LaunchConfig {
    const val DATA_RELATIVE_DIR = "games/th11"
    const val SAVE_RELATIVE_DIR = "saves/th11"
    const val LAST_ERROR_FILE = "last_error.txt"

    /** Reads and removes any error recorded by `:th11` in [saveDir]. */
    fun consumeLastError(saveDir: File): String? {
        val file = File(saveDir, LAST_ERROR_FILE)
        if (!file.isFile) return null
        val text = runCatching { file.readText().trim() }.getOrNull()
        runCatching { file.delete() }
        return text?.takeIf { it.isNotEmpty() }
    }

    /** Extracts a single concise headline from a multi-line TH11 error report. */
    fun headline(errorText: String): String =
        errorText.lineSequence()
            .map { it.trim() }
            .firstOrNull { it.isNotEmpty() }
            ?.take(220)
            ?: "TH11 stopped unexpectedly."
}
