package org.touhou.android

import java.io.File

/**
 * Folder-import and storage layout rules for Touhou 16: Hidden Star in Four Seasons (v1.00a).
 *
 * Uses the same SAF folder selection (`OpenDocumentTree`) flow as TH06–TH13:
 * - Required: `th16.dat` (THA1 v16 archive containing graphics, scripts, SFX, and `thbgm.fmt`)
 * - Optional: `thbgm.dat` (streaming music archive, or `thbgmogg.dat` in the Ogg
 *   build — installed as found and never blocks Play)
 * - Optional: `msgothic.ttc` (falls back to bundled M PLUS 1p Japanese font)
 * - Optional: `scoreth16.dat` (user score file)
 */
internal object Th16ImportRules {
    const val CONTENT_FILE = "th16.dat"
    const val BGM_FILE = "thbgm.dat"
    const val BGM_OGG_FILE = "thbgmogg.dat"
    const val FONT_FILE = FontInstallRules.FILE_NAME
    const val SCORE_FILE = "scoreth16.dat"

    const val ROLE_CONTENT = "game"
    const val ROLE_MUSIC = ImportSteps.STEP_MUSIC
    const val ROLE_FONT = ImportSteps.STEP_FONT
    const val ROLE_SAVE = "save"

    fun isContentName(name: String): Boolean = name.equals(CONTENT_FILE, ignoreCase = true)

    fun isAlternateContentName(name: String): Boolean =
        name.equals("th16e.dat", ignoreCase = true) ||
            name.equals("th16c.dat", ignoreCase = true)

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

    fun isScoreName(name: String): Boolean = name.equals(SCORE_FILE, ignoreCase = true)

    fun contentFile(directory: File): File? {
        if (!directory.isDirectory) return null
        return directory.listFiles()
            ?.firstOrNull { it.isFile && it.length() > 0L && isContentName(it.name) }
    }

    fun bgmFile(directory: File): File? {
        if (!directory.isDirectory) return null
        return directory.listFiles()
            ?.firstOrNull { it.isFile && it.length() > 0L && isBgmName(it.name) }
    }

    fun hasContent(directory: File): Boolean = contentFile(directory) != null

    fun hasMusic(directory: File): Boolean = bgmFile(directory) != null

    fun planFolder(candidates: List<FolderImport.Candidate>): FolderImport.Result {
        if (candidates.isEmpty()) {
            return FolderImport.Result.Rejection(
                "That folder is empty or cannot be read. Pick the folder that holds th16.dat."
            )
        }
        val topLevel = candidates.filter { it.directory == "." }
        val content = topLevel.firstOrNull { isContentName(it.name) }
            ?: topLevel.firstOrNull { isAlternateContentName(it.name) }
            ?: return FolderImport.Result.Rejection(
                "That folder is missing th16.dat. Pick the folder containing your Touhou 16 game files."
            )

        val steps = mutableListOf<FolderImport.Plan>()
        steps += FolderImport.Plan(
            role = ROLE_CONTENT,
            sourceName = content.name,
            targetName = CONTENT_FILE,
            required = true,
            directory = content.directory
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

        return FolderImport.Result.Ready(steps)
    }
}
