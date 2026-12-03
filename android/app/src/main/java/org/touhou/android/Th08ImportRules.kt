package org.touhou.android

import java.io.File

/**
 * File-selection and layout rules for Touhou 8: Imperishable Night (`th08-rs`).
 *
 * Unlike TH06 (six PBG3 archives + loose WAV/POS tracks) and TH07 (PBG4
 * `th07.dat` + separate `bgm/thbgm.fmt` + `thbgm.dat`), TH08 stores `thbgm.fmt`
 * and all sound effects inside `th08.dat` (PBGZ). The engine accepts either:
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

    /** Maps an offered display name to its canonical role and private filename, or null if unused. */
    fun classifyFile(displayName: String): Pair<String, String>? {
        val trimmed = displayName.trim()
        return when {
            isPackContentName(trimmed) -> ROLE_CONTENT to PACK_CONTENT_FILE
            isRawContentName(trimmed) -> ROLE_CONTENT to RAW_CONTENT_FILE
            isPackBgmName(trimmed) -> ROLE_MUSIC to PACK_BGM_FILE
            isRawBgmName(trimmed) -> ROLE_MUSIC to RAW_BGM_FILE
            isFontName(trimmed) -> ROLE_FONT to FONT_FILE
            isScoreName(trimmed) -> ROLE_SAVE to SCORE_FILE
            isConfigName(trimmed) -> ROLE_SAVE to CONFIG_FILE
            else -> null
        }
    }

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

    /** One individually picked file matched to its TH08 role and canonical filename. */
    data class PickedFile(
        val index: Int,
        val role: String,
        val sourceName: String,
        val targetName: String
    )

    sealed class IndividualPlan {
        data class Ready(
            val files: List<PickedFile>,
            val ignoredNames: List<String>
        ) : IndividualPlan()

        data class Rejected(val reason: String) : IndividualPlan()
    }

    /**
     * Plans an individual-file SAF import (`OpenMultipleDocuments`) for TH08.
     *
     * Supports both initial imports (requiring `th08.dat` or `th08.pak`) and
     * additive/recovery imports when [alreadyHasContent] is true (e.g. picking
     * `thbgm.dat` later to add music, or replacing `th08.dat`).
     */
    fun planIndividualFiles(
        displayNames: List<String>,
        alreadyHasContent: Boolean
    ): IndividualPlan {
        if (displayNames.isEmpty()) {
            return IndividualPlan.Rejected(
                "No files were selected. Pick th08.dat (or th08.pak), and optionally thbgm.dat (or thbgm.pak) for music."
            )
        }

        val byTarget = LinkedHashMap<String, PickedFile>()
        val ignored = mutableListOf<String>()

        for ((index, rawName) in displayNames.withIndex()) {
            val classified = classifyFile(rawName)
            if (classified == null) {
                ignored += rawName
                continue
            }
            val (role, target) = classified
            // If both .pak and .dat were picked in one selection, prefer .pak.
            if (role == ROLE_CONTENT && byTarget.containsKey(PACK_CONTENT_FILE) && target == RAW_CONTENT_FILE) {
                continue
            }
            if (role == ROLE_CONTENT && target == PACK_CONTENT_FILE) {
                byTarget.remove(RAW_CONTENT_FILE)
            }
            if (role == ROLE_MUSIC && byTarget.containsKey(PACK_BGM_FILE) && target == RAW_BGM_FILE) {
                continue
            }
            if (role == ROLE_MUSIC && target == PACK_BGM_FILE) {
                byTarget.remove(RAW_BGM_FILE)
            }
            byTarget[target] = PickedFile(index = index, role = role, sourceName = rawName, targetName = target)
        }

        val picked = byTarget.values.toList()
        if (picked.isEmpty()) {
            return IndividualPlan.Rejected(
                "None of those files are Touhou 8 archives. Pick th08.dat (or th08.pak), and optionally " +
                    "thbgm.dat (or thbgm.pak) for music."
            )
        }

        val pickedHasContent = picked.any { it.role == ROLE_CONTENT }
        if (!pickedHasContent && !alreadyHasContent) {
            return IndividualPlan.Rejected(
                "Missing required TH08 game archive (th08.dat or th08.pak). Select th08.dat first, " +
                    "together with thbgm.dat if you want music."
            )
        }

        return IndividualPlan.Ready(files = picked, ignoredNames = ignored)
    }
}
