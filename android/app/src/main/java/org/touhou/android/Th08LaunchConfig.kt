package org.touhou.android

import java.io.File

/**
 * Private storage paths and crash/failure record helpers for TH08 (`filesDir/saves/th08/`).
 *
 * Mirrors [LaunchCrashNote] for TH06: reads and consumes `<saves/th08>/last_error.txt`
 * when the isolated `:th08` engine process stops unexpectedly so [MainActivity]
 * can display a copyable [LaunchReport].
 */
internal object Th08LaunchConfig {
    const val LAST_ERROR_NAME = "last_error.txt"
    const val LOG_NAME = "th08.log"
    const val SAVE_RELATIVE_DIR = "saves/th08"
    const val DATA_RELATIVE_DIR = "games/th08"

    /** Removes any stale `last_error.txt` before starting a fresh TH08 session. */
    fun clearLastError(savesDir: File) {
        runCatching { File(savesDir, LAST_ERROR_NAME).delete() }
    }

    /**
     * Reads and deletes `last_error.txt` written by `libth08.so` when startup or
     * runtime fails, or returns null when no failure was recorded.
     */
    fun consumeLastError(savesDir: File): String? {
        val file = File(savesDir, LAST_ERROR_NAME)
        if (!file.isFile) return null
        val text = runCatching { file.readText(Charsets.UTF_8) }.getOrNull()
        runCatching { file.delete() }
        return text?.trim()?.takeIf { it.isNotEmpty() }
    }

    /** Extracts a concise single-line user-facing reason from `last_error.txt`. */
    fun headline(errorText: String): String {
        val lines = errorText.lines().map { it.trim() }.filter { it.isNotEmpty() }
        val first = lines.firstOrNull { !it.startsWith("th08 ") && !it.startsWith("backtrace") }
            ?: lines.firstOrNull()
            ?: "The TH08 engine stopped unexpectedly."
        return if (first.length <= 220) first else first.take(217) + "..."
    }
}
