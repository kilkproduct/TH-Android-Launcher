package org.touhou.android

import java.io.File

/**
 * Folder-import and storage layout rules for Touhou 12: Undefined Fantastic Object.
 *
 * Unlike TH10/TH11, the native TH12 engine (`saekaze/th12-switch`) reads its
 * sound-effect table, bullet-type table, and camera planes directly from the
 * original Touhou 12 v1.00b executable (`th12.exe`), so BOTH `th12.dat` AND
 * `th12.exe` are strictly required before Play is enabled:
 * - Required: `th12.dat` (THA1 resource archive)
 * - Required: `th12.exe` (Touhou 12 v1.00b executable)
 * - Optional: `thbgm.dat` (ZWAV streaming music — never blocks Play)
 * - Optional: `msgothic.ttc` / `msmincho.ttc` (falls back to bundled M PLUS 1p Japanese font)
 * - Optional: `scoreth12.dat` / `th12.cfg` (user progress/config seed files)
 */
internal object Th12ImportRules {
    const val CONTENT_FILE = "th12.dat"
    const val EXECUTABLE_FILE = "th12.exe"
    const val BGM_FILE = "thbgm.dat"
    const val BGM_OGG_FILE = "thbgmogg.dat"
    const val FONT_FILE = FontInstallRules.FILE_NAME
    const val MINCHO_FONT_FILE = "msmincho.ttc"
    const val SCORE_FILE = "scoreth12.dat"
    const val CONFIG_FILE = "th12.cfg"

    const val ROLE_CONTENT = "game"
    const val ROLE_EXECUTABLE = "executable"
    const val ROLE_MUSIC = ImportSteps.STEP_MUSIC
    const val ROLE_FONT = ImportSteps.STEP_FONT
    const val ROLE_SAVE = "save"

    fun isContentName(name: String): Boolean = name.equals(CONTENT_FILE, ignoreCase = true)

    fun isAlternateContentName(name: String): Boolean =
        name.equals("th12e.dat", ignoreCase = true) ||
            name.equals("th12c.dat", ignoreCase = true)

    fun isAnyContentCandidateName(name: String): Boolean =
        isContentName(name) || isAlternateContentName(name)

    fun isExecutableName(name: String): Boolean = name.equals(EXECUTABLE_FILE, ignoreCase = true)

    fun isAlternateExecutableName(name: String): Boolean =
        name.equals("th12e.exe", ignoreCase = true) ||
            name.equals("th12c.exe", ignoreCase = true)

    /**
     * True for the music archive, under either name a Touhou release gives it.
     *
     * `thbgm.dat` is the streaming PCM archive most titles ship. TH13's music build
     * ships the same tracks as Ogg Vorbis in `thbgmogg.dat`, and an import that only
     * knew the first name silently imported no music at all for it.
     */
    fun isBgmName(name: String): Boolean =
        name.equals(BGM_FILE, ignoreCase = true) || name.equals(BGM_OGG_FILE, ignoreCase = true)

    /** The name the engine opens: an Ogg-build archive keeps its own file name. */
    fun bgmTargetName(name: String): String =
        if (name.equals(BGM_OGG_FILE, ignoreCase = true)) BGM_OGG_FILE else BGM_FILE

    fun isFontName(name: String): Boolean =
        name.equals(FONT_FILE, ignoreCase = true) || name.equals("msgothic.ttf", ignoreCase = true)

    fun isMinchoFontName(name: String): Boolean =
        name.equals(MINCHO_FONT_FILE, ignoreCase = true) || name.equals("msmincho.ttf", ignoreCase = true)

    fun isAnyFontName(name: String): Boolean = isFontName(name) || isMinchoFontName(name)

    fun isScoreName(name: String): Boolean = name.equals(SCORE_FILE, ignoreCase = true)
    fun isConfigName(name: String): Boolean = name.equals(CONFIG_FILE, ignoreCase = true)

    /** Returns the installed `th12.dat` file in [directory], or null if missing/empty. */
    fun contentFile(directory: File): File? {
        if (!directory.isDirectory) return null
        return directory.listFiles()
            ?.firstOrNull { it.isFile && it.length() > 0L && isContentName(it.name) }
    }

    /** Returns the installed `th12.exe` file in [directory], or null if missing/empty. */
    fun executableFile(directory: File): File? {
        if (!directory.isDirectory) return null
        return directory.listFiles()
            ?.firstOrNull { it.isFile && it.length() > 0L && isExecutableName(it.name) }
    }

    /** Returns the installed `thbgm.dat` file in [directory], or null if missing/empty. */
    fun bgmFile(directory: File): File? {
        if (!directory.isDirectory) return null
        return directory.listFiles()
            ?.firstOrNull { it.isFile && it.length() > 0L && isBgmName(it.name) }
    }

    /** True when [directory] contains both required files (`th12.dat` and `th12.exe`). */
    fun hasRequiredFiles(directory: File): Boolean =
        contentFile(directory) != null && executableFile(directory) != null

    /** True when [directory] contains an optional `thbgm.dat`. */
    fun hasMusic(directory: File): Boolean = bgmFile(directory) != null

    /**
     * Builds the folder import copy plan for TH12 from [candidates].
     *
     * Requires both `th12.dat` (or static-patched `th12e.dat`/`th12c.dat`) AND
     * `th12.exe` (or `th12e.exe`/`th12c.exe`) from the folder root; searches root
     * and `BGM/`/`music/` for optional `thbgm.dat`.
     */
    fun planFolder(candidates: List<FolderImport.Candidate>): FolderImport.Result {
        if (candidates.isEmpty()) {
            return FolderImport.Result.Rejection(
                "That folder is empty or cannot be read. Pick the folder containing your Touhou 12 game files."
            )
        }
        val topLevel = candidates.filter { it.directory == "." }
        val content = topLevel.firstOrNull { isContentName(it.name) }
            ?: topLevel.firstOrNull { isAlternateContentName(it.name) }
        val executable = topLevel.firstOrNull { isExecutableName(it.name) }
            ?: topLevel.firstOrNull { isAlternateExecutableName(it.name) }

        if (content == null && executable == null) {
            return FolderImport.Result.Rejection(
                "That folder is missing th12.dat and th12.exe. Pick the folder containing your Touhou 12 (v1.00b) game files."
            )
        }
        if (content == null) {
            return FolderImport.Result.Rejection(
                "That folder is missing th12.dat. Pick the folder containing your Touhou 12 game files."
            )
        }
        if (executable == null) {
            return FolderImport.Result.Rejection(
                "That folder is missing th12.exe (v1.00b). Touhou 12 requires both th12.dat and th12.exe."
            )
        }

        val steps = mutableListOf<FolderImport.Plan>()
        steps += FolderImport.Plan(
            role = ROLE_CONTENT,
            sourceName = content.name,
            targetName = CONTENT_FILE,
            required = true,
            directory = content.directory
        )
        steps += FolderImport.Plan(
            role = ROLE_EXECUTABLE,
            sourceName = executable.name,
            targetName = EXECUTABLE_FILE,
            required = true,
            directory = executable.directory
        )

        val bgm = candidates
            .filter { isBgmName(it.name) }
            .sortedWith(compareBy { it.directory != "." })
            .firstOrNull()
        if (bgm != null) {
            steps += FolderImport.Plan(
                role = ROLE_MUSIC,
                sourceName = bgm.name,
                targetName = bgmTargetName(bgm.name),
                required = false,
                directory = bgm.directory
            )
        }

        val gothicFont = topLevel.firstOrNull { isFontName(it.name) }
        if (gothicFont != null) {
            steps += FolderImport.Plan(
                role = ROLE_FONT,
                sourceName = gothicFont.name,
                targetName = FONT_FILE,
                required = false,
                directory = gothicFont.directory
            )
        }

        val minchoFont = topLevel.firstOrNull { isMinchoFontName(it.name) }
        if (minchoFont != null) {
            steps += FolderImport.Plan(
                role = ROLE_FONT,
                sourceName = minchoFont.name,
                targetName = MINCHO_FONT_FILE,
                required = false,
                directory = minchoFont.directory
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
