package org.touhou.android

import android.content.Context
import java.io.File

/** Registration is derived from atomically installed private game directories, never external paths. */
internal class GameRegistry(context: Context) {
    private val appContext = context.applicationContext
    private val filesDir = context.filesDir
    private val root = File(filesDir, "games")
    fun isImported(gameId: String): Boolean = when (gameId) {
        "th06" -> {
            val dir = File(root, gameId)
            val names = dir.listFiles()?.filter { it.isFile && it.length() > 0L }?.map { it.name }.orEmpty()
            val required = Th06ImportRules.requiredArchiveSet(names)
            required != null && required.all { wanted -> Th06ImportRules.matchingArchiveName(names, wanted) != null }
        }
        "th07" -> {
            // th07.dat alone decides whether the title is installed. Music is asked
            // for separately, and the font is not the folder's to supply — the app
            // writes its own before the engine starts — so neither may gate Play.
            val files = File(root, gameId).listFiles()?.filter { it.isFile }.orEmpty()
            val names = files.map { it.name }
            val actual = Th07ImportRules.matchingName(names, Th07ImportRules.gameFile)
            actual != null && (files.firstOrNull { it.name == actual }?.length() ?: 0L) > 0L
        }
        "th075" -> {
            // TH07.5 needs at least one .dat archive from the user's own import.
            val files = File(root, gameId).listFiles()?.filter { it.isFile && it.length() > 0L }.orEmpty()
            files.any { it.name.endsWith(".dat", ignoreCase = true) }
        }
        "th095" -> {
            // th095.dat and thbgm.dat together decide installation: the engine
            // opens both by name and refuses to start without either (upstream
            // README, "Game files").
            val files = File(root, gameId).listFiles()?.filter { it.isFile && it.length() > 0L }.orEmpty()
            val names = files.map { it.name.lowercase() }
            "th095.dat" in names && "thbgm.dat" in names
        }
        "th08" -> {
            // th08.dat (PBGZ) or th08.pak (T8PK) decides whether TH08 is installed.
            // Music (thbgm.dat / thbgm.pak) and custom fonts are optional.
            Th08ImportRules.hasContent(File(root, gameId))
        }
        "th09" -> {
            // th09.dat (PBGZ) decides whether TH09 is installed.
            // Music (thbgm.dat) and custom fonts are optional.
            Th09ImportRules.hasContent(File(root, gameId))
        }
        "th10" -> {
            // th10.dat (THA1) decides whether TH10 is installed.
            // Music (thbgm.dat) and custom fonts are optional.
            Th10ImportRules.hasContent(File(root, gameId))
        }
        "th11" -> {
            // th11.dat (THA1) decides whether TH11 is installed.
            // Music (thbgm.dat) and custom fonts are optional.
            Th11ImportRules.hasContent(File(root, gameId))
        }
        "th12" -> {
            // Both th12.dat (THA1) and th12.exe (v1.00b) are required for TH12.
            // Music (thbgm.dat) and custom fonts are optional.
            Th12ImportRules.hasRequiredFiles(File(root, gameId))
        }
        "th13" -> {
            // th13.dat (THA1 v13) decides whether TH13 is installed.
            // Music (thbgm.dat) and custom fonts are optional.
            Th13ImportRules.hasContent(File(root, gameId))
        }
        "th14" -> {
            // th14.dat (THA1 v14) decides whether TH14 is installed.
            // Music (thbgm.dat) and custom fonts are optional.
            Th14ImportRules.hasContent(File(root, gameId))
        }
        "th15" -> {
            // th15.dat (THA1 v15) decides whether TH15 is installed.
            // Music (thbgm.dat) and custom fonts are optional.
            Th15ImportRules.hasContent(File(root, gameId))
        }
        "th16" -> {
            // th16.dat (THA1 v16) decides whether TH16 is installed.
            // Music (thbgm.dat) and custom fonts are optional.
            Th16ImportRules.hasContent(File(root, gameId))
        }
        "th17" -> {
            // th17.dat (THA1 v17) decides whether TH17 is installed.
            // Music (thbgm.dat) and custom fonts are optional.
            Th17ImportRules.hasContent(File(root, gameId))
        }
        "th19" -> {
            // th19.dat (THA1 v19) decides whether TH19 is installed.
            // Music (thbgm.dat) and custom fonts are optional.
            Th19ImportRules.hasContent(File(root, gameId))
        }
        "th20" -> {
            // th20.dat (THA1 v20) decides whether TH20 is installed.
            // Music (thbgm.dat) and custom fonts are optional.
            Th20ImportRules.hasContent(File(root, gameId))
        }
        else -> false
    }

    /**
     * Whether the font a title draws its text with is present and non-empty.
     *
     * The engines open a font by name from their own game directory, and they do
     * not agree on the name: TH07 opens `msgothic.ttc` only, while TH06 opens that
     * and then its own fallback, where the app's bundled font is given to it. So
     * every name the title would accept counts, not just the first. Kept separate
     * from [isImported] because TH06 counts as imported without a font — its
     * archives are what the import supplies — while a launch still needs one.
     */
    fun hasFont(gameId: String): Boolean {
        val directory = File(root, gameId)
        return FontInstallRules.namesFor(gameId).any { name ->
            val font = File(directory, name)
            font.isFile && font.length() > 0L
        }
    }

    /** Whether an English patch from Touhou Patch Center has been installed for [gameId]. */
    fun hasEnglishPatch(gameId: String): Boolean = when (gameId) {
        "th08" -> Th08PatchNative.hasEnglishPack(
            GameStorage.savesDirPath(GameStorage.roots(appContext), gameId)
        )
        "th06", "th07", "th09", "th10", "th11", "th12", "th13", "th14", "th15", "th16", "th17", "th19", "th20" ->
            // Current home first (languages/<id>/.installed); the legacy
            // marker under the game folder counts until migration copies it.
            File(
                GameStorage.languagesDirPath(GameStorage.roots(appContext), gameId),
                TranslationInstaller.INSTALLED_MARKER
            ).isFile || File(
                File(File(root, gameId), TranslationInstaller.OVERLAY_DIR_NAME),
                TranslationInstaller.INSTALLED_MARKER
            ).isFile
        else -> false
    }
}
