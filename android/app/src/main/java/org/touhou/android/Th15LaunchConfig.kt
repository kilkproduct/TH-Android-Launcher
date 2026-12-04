package org.touhou.android

import java.io.File

/**
 * Storage path conventions and error handoff for Touhou 15: Legacy of Lunatic Kingdom (`:th15`).
 */
internal object Th15LaunchConfig {
    const val DATA_RELATIVE_DIR = "games/th15"
    const val SAVE_RELATIVE_DIR = "saves/th15"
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
            ?: "TH15 stopped unexpectedly."
}
