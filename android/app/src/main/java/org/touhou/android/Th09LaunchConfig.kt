package org.touhou.android

import java.io.File

/**
 * Storage path conventions, crash/error handoff, and netplay preferences for TH09.
 *
 * Mirrors [Th08LaunchConfig] so the isolated `:th09` process reports startup or
 * runtime failures cleanly back to [MainActivity] through `last_error.txt`.
 */
internal object Th09LaunchConfig {
    const val DATA_RELATIVE_DIR = "games/th09"
    const val SAVE_RELATIVE_DIR = "saves/th09"
    const val LAST_ERROR_FILE = "last_error.txt"

    const val NETPLAY_PREFS_FILE = "th09_netplay"
    const val KEY_RELAY_URL = "relay_url"
    const val KEY_BUILD_ID = "build_id"
    const val DEFAULT_BUILD_ID = "th09-android-1.50a"

    /** Reads and removes any error recorded by `:th09` in [saveDir]. */
    fun consumeLastError(saveDir: File): String? {
        val file = File(saveDir, LAST_ERROR_FILE)
        if (!file.isFile) return null
        val text = runCatching { file.readText().trim() }.getOrNull()
        runCatching { file.delete() }
        return text?.takeIf { it.isNotEmpty() }
    }

    /** Extracts a single concise headline from a multi-line TH09 error report. */
    fun headline(errorText: String): String =
        errorText.lineSequence()
            .map { it.trim() }
            .firstOrNull { it.isNotEmpty() }
            ?.take(220)
            ?: "TH09 stopped unexpectedly."
}
