package org.touhou.android

import java.io.File

/**
 * Storage path conventions and error handoff for Touhou 17: Wily Beast and Weakest Creature (`:th17`).
 */
internal object Th17LaunchConfig {
    const val DATA_RELATIVE_DIR = "games/th17"
    const val SAVE_RELATIVE_DIR = "saves/th17"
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
            ?: "TH17 stopped unexpectedly."
}
