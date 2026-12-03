package org.touhou.android

import java.io.File

/**
 * Storage path conventions and crash/error handoff for TH10.
 *
 * Mirrors [Th09LaunchConfig] so the isolated `:th10` process reports startup or
 * runtime failures cleanly back to [MainActivity] through `last_error.txt`.
 */
internal object Th10LaunchConfig {
    const val DATA_RELATIVE_DIR = "games/th10"
    const val SAVE_RELATIVE_DIR = "saves/th10"
    const val LAST_ERROR_FILE = "last_error.txt"

    /** Reads and removes any error recorded by `:th10` in [saveDir]. */
    fun consumeLastError(saveDir: File): String? {
        val file = File(saveDir, LAST_ERROR_FILE)
        if (!file.isFile) return null
        val text = runCatching { file.readText().trim() }.getOrNull()
        runCatching { file.delete() }
        return text?.takeIf { it.isNotEmpty() }
    }

    /** Extracts a single concise headline from a multi-line TH10 error report. */
    fun headline(errorText: String): String =
        errorText.lineSequence()
            .map { it.trim() }
            .firstOrNull { it.isNotEmpty() }
            ?.take(220)
            ?: "TH10 stopped unexpectedly."
}
