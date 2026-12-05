package org.touhou.android

import java.io.File

/**
 * Storage path conventions and error handoff for Touhou 13: Ten Desires (`:th13`).
 */
internal object Th13LaunchConfig {
    const val DATA_RELATIVE_DIR = "games/th13"
    const val SAVE_RELATIVE_DIR = "saves/th13"
    const val LAST_ERROR_FILE = "last_error.txt"

    /** Reads and removes any error recorded by `:th13` in [saveDir]. */
    fun consumeLastError(saveDir: File): String? {
        val file = File(saveDir, LAST_ERROR_FILE)
        if (!file.isFile) return null
        val text = runCatching { file.readText().trim() }.getOrNull()
        runCatching { file.delete() }
        return text?.takeIf { it.isNotEmpty() }
    }

    /** Extracts a single concise headline from a multi-line TH13 error report. */
    fun headline(errorText: String): String =
        errorText.lineSequence()
            .map { it.trim() }
            .firstOrNull { it.isNotEmpty() }
            ?.take(220)
            ?: "TH13 stopped unexpectedly."
}
