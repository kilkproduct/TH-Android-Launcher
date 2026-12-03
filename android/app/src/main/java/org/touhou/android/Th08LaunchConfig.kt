package org.touhou.android

import java.io.File

/**
 * Launcher-to-engine handoff files for TH08 (`filesDir/saves/th08/`).
 *
 * `th08-rs` reads `<saves/th08>/launch.cfg` on startup (one-shot, deleted after
 * reading) and writes `<saves/th08>/last_error.txt` and `<saves/th08>/th08.log`
 * when startup or runtime fails. Keeping the formatting and error parsing in
 * pure Kotlin makes the contract testable on the JVM.
 */
internal object Th08LaunchConfig {
    const val LAUNCH_CFG_NAME = "launch.cfg"
    const val LAST_ERROR_NAME = "last_error.txt"
    const val LOG_NAME = "th08.log"
    const val SAVE_RELATIVE_DIR = "saves/th08"
    const val DATA_RELATIVE_DIR = "games/th08"

    /**
     * Renders the one-shot `launch.cfg` passed into `th08-rs` on launch.
     *
     * Disables `th08-rs`'s built-in reference touch overlay (`touch_mode = off`)
     * and unfocused port-menu popup (`pause_unfocused = off`) so TH08 uses the
     * app's exact shared [TouchBoardView] controls and authentic in-game pause
     * flow identical to TH06 and TH07. When a usable font file exists in
     * `games/th08/msgothic.ttc`, points `th08-rs` at it so dialogue rendering
     * matches the player's chosen or bundled font.
     */
    fun render(fontFile: File?): String = buildString {
        appendLine("touch_mode = off")
        appendLine("pause_unfocused = off")
        if (fontFile != null && fontFile.isFile && fontFile.length() > 0L) {
            appendLine("font = ${fontFile.absolutePath}")
        }
    }

    /** Writes `launch.cfg` atomically into [savesDir]. */
    fun write(savesDir: File, fontFile: File?): Boolean {
        return try {
            if (!savesDir.isDirectory && !savesDir.mkdirs()) return false
            val target = File(savesDir, LAUNCH_CFG_NAME)
            val temp = File(savesDir, ".incoming-$LAUNCH_CFG_NAME")
            temp.writeText(render(fontFile), Charsets.UTF_8)
            if (target.exists() && !target.delete()) {
                temp.delete()
                return false
            }
            if (!temp.renameTo(target)) {
                temp.delete()
                return false
            }
            true
        } catch (_: Exception) {
            false
        }
    }

    /** Removes any stale `last_error.txt` before starting a fresh TH08 session. */
    fun clearLastError(savesDir: File) {
        runCatching { File(savesDir, LAST_ERROR_NAME).delete() }
    }

    /**
     * Reads and deletes `last_error.txt` written by `th08-rs` when startup or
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
