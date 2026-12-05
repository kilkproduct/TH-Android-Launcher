package org.touhou.android

import java.io.File

/**
 * Storage path conventions and error handoff for Touhou 20: Fossilized Wonders (`:th20`).
 */
internal object Th20LaunchConfig {
    const val DATA_RELATIVE_DIR = "games/th20"
    const val SAVE_RELATIVE_DIR = "saves/th20"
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
            ?: "TH20 stopped unexpectedly."
}
