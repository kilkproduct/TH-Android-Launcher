package org.touhou.android

import java.io.File

/**
 * Folder-import and layout rules for Touhou 8: Imperishable Night (`th08-rs`).
 *
 * Uses the exact same folder selection (`OpenDocumentTree`) flow as TH06 and
 * TH07. Inside the chosen folder, the engine accepts either:
 * - Raw retail archives: `th08.dat` (required) + optional `thbgm.dat` (ZWAV v1, 0x800).
 * - Repacked archives: `th08.pak` (required) + optional `thbgm.pak` (Ogg Vorbis).
 *
 * When both `.pak` and `.dat` are present, the engine prefers `.pak`.
 * Music is always optional and never blocks Play.
 */
internal object Th08ImportRules {
    const val RAW_CONTENT_FILE = "th08.dat"
    const val PACK_CONTENT_FILE = "th08.pak"
    const val RAW_BGM_FILE = "thbgm.dat"
    const val PACK_BGM_FILE = "thbgm.pak"
    const val FONT_FILE = FontInstallRules.FILE_NAME
    const val SCORE_FILE = "score.dat"
    const val CONFIG_FILE = "th08.cfg"

    const val ROLE_CONTENT = "game"
    const val ROLE_MUSIC = ImportSteps.STEP_MUSIC
    const val ROLE_FONT = ImportSteps.STEP_FONT
    const val ROLE_SAVE = "save"

    fun isRawContentName(name: String): Boolean = name.equals(RAW_CONTENT_FILE, ignoreCase = true)
    fun isPackContentName(name: String): Boolean = name.equals(PACK_CONTENT_FILE, ignoreCase = true)
    fun isContentName(name: String): Boolean = isRawContentName(name) || isPackContentName(name)

    fun isRawBgmName(name: String): Boolean = name.equals(RAW_BGM_FILE, ignoreCase = true)
    fun isPackBgmName(name: String): Boolean = name.equals(PACK_BGM_FILE, ignoreCase = true)
    fun isBgmName(name: String): Boolean = isRawBgmName(name) || isPackBgmName(name)

    fun isFontName(name: String): Boolean =
        name.equals(FONT_FILE, ignoreCase = true) || name.equals("msgothic.ttf", ignoreCase = true)

    fun isScoreName(name: String): Boolean = name.equals(SCORE_FILE, ignoreCase = true)
    fun isConfigName(name: String): Boolean = name.equals(CONFIG_FILE, ignoreCase = true)

    /** True when the installed directory contains a non-empty TH08 content archive. */
    fun hasContent(directory: File): Boolean = contentFile(directory) != null

    /** Returns the active content archive in [directory] (`th08.pak` preferred over `th08.dat`). */
    fun contentFile(directory: File): File? {
        if (!directory.isDirectory) return null
        val files = directory.listFiles()?.filter { it.isFile && it.length() > 0L }.orEmpty()
        return files.firstOrNull { isPackContentName(it.name) }
            ?: files.firstOrNull { isRawContentName(it.name) }
    }

    /** Returns the active BGM archive in [directory] (`thbgm.pak` preferred over `thbgm.dat`). */
    fun bgmFile(directory: File): File? {
        if (!directory.isDirectory) return null
        val files = directory.listFiles()?.filter { it.isFile && it.length() > 0L }.orEmpty()
        return files.firstOrNull { isPackBgmName(it.name) }
            ?: files.firstOrNull { isRawBgmName(it.name) }
    }

    /** True when the installed directory has an optional TH08 music archive. */
    fun hasMusic(directory: File): Boolean = bgmFile(directory) != null

    /**
     * Plans a folder import for TH08 from [candidates] (matching [FolderImport] conventions).
     *
     * Top-level files are inspected; `th08.pak` or `th08.dat` is required.
     * Music (`thbgm.pak` or `thbgm.dat`), font (`msgothic.ttc`), and optional
     * seed files (`score.dat`, `th08.cfg`) are included when present.
     */
    fun planFolder(candidates: List<FolderImport.Candidate>): FolderImport.Result {
        if (candidates.isEmpty()) {
            return FolderImport.Result.Rejection(
                "That folder is empty or cannot be read. Pick the folder that holds th08.dat (or th08.pak)."
            )
        }
        val topLevel = candidates.filter { it.directory == "." }
        val content = topLevel.firstOrNull { isPackContentName(it.name) }
            ?: topLevel.firstOrNull { isRawContentName(it.name) }
            ?: return FolderImport.Result.Rejection(
                "That folder is missing th08.dat (or th08.pak). Pick the folder containing your Touhou 8 game files."
            )

        val steps = mutableListOf<FolderImport.Plan>()
        val contentTarget = if (isPackContentName(content.name)) PACK_CONTENT_FILE else RAW_CONTENT_FILE
        steps += FolderImport.Plan(
            role = ROLE_CONTENT,
            sourceName = content.name,
            targetName = contentTarget,
            required = true,
            directory = content.directory
        )

        val bgm = topLevel.firstOrNull { isPackBgmName(it.name) }
            ?: topLevel.firstOrNull { isRawBgmName(it.name) }
        if (bgm != null) {
            val bgmTarget = if (isPackBgmName(bgm.name)) PACK_BGM_FILE else RAW_BGM_FILE
            steps += FolderImport.Plan(
                role = ROLE_MUSIC,
                sourceName = bgm.name,
                targetName = bgmTarget,
                required = false,
                directory = bgm.directory
            )
        }

        val font = topLevel.firstOrNull { isFontName(it.name) }
        if (font != null) {
            steps += FolderImport.Plan(
                role = ROLE_FONT,
                sourceName = font.name,
                targetName = FONT_FILE,
                required = false,
                directory = font.directory
            )
        }

        val score = topLevel.firstOrNull { isScoreName(it.name) }
        if (score != null) {
            steps += FolderImport.Plan(
                role = ROLE_SAVE,
                sourceName = score.name,
                targetName = SCORE_FILE,
                required = false,
                directory = score.directory
            )
        }

        val config = topLevel.firstOrNull { isConfigName(it.name) }
        if (config != null) {
            steps += FolderImport.Plan(
                role = ROLE_SAVE,
                sourceName = config.name,
                targetName = CONFIG_FILE,
                required = false,
                directory = config.directory
            )
        }

        return FolderImport.Result.Ready(steps)
    }
}
