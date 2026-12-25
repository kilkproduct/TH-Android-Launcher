package org.touhou.android

import android.content.Context
import android.os.Build
import java.io.File
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Central owner of where per-game mutable data lives.
 *
 * Layout under the resolved shared root:
 * - `saves/<game-id>/` — everything an engine writes (scores, configs,
 *   replays, unlocks, its own `last_error.txt`).
 * - `languages/<game-id>/` — downloaded language packs: overlay files at
 *   the root, TH06 translated archives beside them, `.installed` marker
 *   written last by the installer.
 * - `backups/` — exported save-archive `.zip` files (Save Manager):
 *   automatic exports land here ready to re-import, a validated restore
 *   parks its pre-restore safety copy here first, and the player can
 *   rename or delete backups from Settings.
 *
 * The shared root is the app's own Android/media directory
 * (`/storage/emulated/0/Android/media/org.touhou.android/`) where the
 * platform exposes it (API 29+, `getExternalMediaDirs()`): app-private
 * access with no storage permission, but visible to the player in a file
 * manager. Older releases (or a device with no external volume) fall back
 * to the app-specific external files dir, and finally to internal storage
 * — the same directory saves already lived in, so the fallback never
 * strands data. Imported game data itself (`filesDir/games/<id>/`) is the
 * player's own copy and does not move.
 *
 * [migrateGame] copies legacy internal saves
 * (`filesDir/saves/<id>/`) and language overlays
 * (`filesDir/games/<id>/thpatch/`) into this layout: existing destinations
 * are never overwritten, every copy is length-verified before it counts,
 * and the legacy files are left in place — migration copies, it never
 * deletes.
 */
internal object GameStorage {
    const val SAVES_DIR_NAME = "saves"
    const val LANGUAGES_DIR_NAME = "languages"
    const val BACKUPS_DIR_NAME = "backups"
    private const val MIGRATING_SUFFIX = ".migrating"
    private const val WRITE_CHECK_NAME = ".storage-write-check"

    /** Per-game migration bounds: saves and packs are small, but a legacy
     *  folder is untrusted input — cap the work instead of trusting it. */
    const val MAX_MIGRATION_FILES = 20_000
    const val MAX_MIGRATION_BYTES: Long = 512L * 1024 * 1024
    private const val MAX_ERRORS = 8

    enum class RootKind { ANDROID_MEDIA, EXTERNAL_FILES, INTERNAL_FALLBACK }

    data class Roots(
        /** `filesDir` — legacy internal root (imported games, old saves). */
        val internalFiles: File,
        /** Resolved shared root that `saves/` and `languages/` live under. */
        val sharedRoot: File,
        val kind: RootKind,
    ) {
        val savesRoot: File get() = File(sharedRoot, SAVES_DIR_NAME)
        val languagesRoot: File get() = File(sharedRoot, LANGUAGES_DIR_NAME)
        val backupsRoot: File get() = File(sharedRoot, BACKUPS_DIR_NAME)
    }

    data class MigrationResult(
        val gameId: String,
        val copiedFiles: Int = 0,
        val copiedBytes: Long = 0L,
        val skippedExisting: Int = 0,
        val errors: List<String> = emptyList(),
    ) {
        /** Worth a diagnostics line: something moved, or something failed. */
        val changed: Boolean get() = copiedFiles > 0 || errors.isNotEmpty()
    }

    // ------------------------------------------------------------ resolution

    @JvmStatic
    fun roots(context: Context): Roots {
        val internal = context.filesDir
        mediaRoot(context)?.let { return Roots(internal, it, RootKind.ANDROID_MEDIA) }
        context.getExternalFilesDir(null)?.let { return Roots(internal, it, RootKind.EXTERNAL_FILES) }
        return Roots(internal, internal, RootKind.INTERNAL_FALLBACK)
    }

    private fun mediaRoot(context: Context): File? {
        // getExternalMediaDirs (the app's Android/media directory) is API 29+.
        if (Build.VERSION.SDK_INT < 29) return null
        return try {
            context.getExternalMediaDirs().firstOrNull { it != null }
        } catch (_: Exception) {
            null
        }
    }

    @JvmStatic
    fun savesRoot(context: Context): File = roots(context).savesRoot

    @JvmStatic
    fun languagesRoot(context: Context): File = roots(context).languagesRoot

    /** Root of the exported save-backup zips (Save Manager). */
    @JvmStatic
    fun backupsRoot(context: Context): File = roots(context).backupsRoot

    /** Path-only backups root for a resolved [Roots]. */
    fun backupsDirPath(roots: Roots): File = roots.backupsRoot

    /** The game's save directory, created if needed. Throws when it cannot
     *  be created: launching into a save dir that silently does not exist
     *  loses the player's progress without a word. */
    @JvmStatic
    fun savesDir(context: Context, gameId: String): File = savesDir(roots(context), gameId)

    @JvmStatic
    fun languagesDir(context: Context, gameId: String): File = languagesDir(roots(context), gameId)

    // ---------------------------------------------------------------- layout

    /** Path-only accessors for Java activities: no IO, no checked exception. */
    @JvmStatic
    fun saveDirPath(context: Context, gameId: String): File = savesDirPath(roots(context), gameId)

    @JvmStatic
    fun languageDirPath(context: Context, gameId: String): File = languagesDirPath(roots(context), gameId)

    fun savesDirPath(roots: Roots, gameId: String): File = File(roots.savesRoot, gameId)

    fun languagesDirPath(roots: Roots, gameId: String): File = File(roots.languagesRoot, gameId)

    fun savesDir(roots: Roots, gameId: String): File =
        savesDirPath(roots, gameId).also { ensureDirectory(it) }

    fun languagesDir(roots: Roots, gameId: String): File =
        languagesDirPath(roots, gameId).also { ensureDirectory(it) }

    fun legacySavesDir(roots: Roots, gameId: String): File =
        File(roots.internalFiles, "$SAVES_DIR_NAME/$gameId")

    fun legacyGameDir(roots: Roots, gameId: String): File =
        File(roots.internalFiles, "games/$gameId")

    fun legacyOverlayDir(roots: Roots, gameId: String): File =
        File(legacyGameDir(roots, gameId), TranslationInstaller.OVERLAY_DIR_NAME)

    private fun ensureDirectory(dir: File) {
        if (!dir.isDirectory && !dir.mkdirs()) {
            throw IOException("Could not create storage folder ${dir.absolutePath}")
        }
    }

    // ------------------------------------------------------------- migration

    fun migrateGame(roots: Roots, gameId: String): MigrationResult {
        val budget = CopyBudget()
        val errors = mutableListOf<String>()
        var copiedFiles = 0
        var copiedBytes = 0L
        var skippedExisting = 0

        fun recordError(message: String) {
            if (errors.size < MAX_ERRORS) errors += message
        }

        fun copyMissing(source: File, dest: File, label: String) {
            when (copyMissingFile(source, dest, budget)) {
                CopyOutcome.COPIED -> {
                    copiedFiles++
                    copiedBytes += source.length()
                }
                CopyOutcome.SKIPPED_EXISTING -> skippedExisting++
                CopyOutcome.BUDGET_EXHAUSTED -> recordError("$label: migration budget reached")
                CopyOutcome.FAILED -> recordError("$label: copy failed")
            }
        }

        // Saves: legacy internal saves -> shared saves (no-op when the
        // shared root IS the internal root: same path, nothing to copy).
        val legacySaves = legacySavesDir(roots, gameId)
        val currentSaves = savesDirPath(roots, gameId)
        if (legacySaves.absolutePath != currentSaves.absolutePath) {
            for (source in filesUnder(legacySaves)) {
                val rel = source.relativeTo(legacySaves)
                copyMissing(source, File(currentSaves, rel.path), "saves/${rel.path}")
                if (budget.exhausted) break
            }
        }

        // Language overlay: legacy thpatch/ -> languages/<id>/.
        val legacyOverlay = legacyOverlayDir(roots, gameId)
        val currentLanguages = languagesDirPath(roots, gameId)
        for (source in filesUnder(legacyOverlay)) {
            val rel = source.relativeTo(legacyOverlay)
            copyMissing(source, File(currentLanguages, rel.path), "languages/${rel.path}")
            if (budget.exhausted) break
        }

        // TH06's old installer overwrote translated archives into the game
        // folder itself. Only a completed legacy install (marker present,
        // written last at commit) proves those .dat files are translations
        // rather than the player's own game data, so only then do they
        // follow the pack into languages/th06/.
        if (gameId == "th06" &&
            File(legacyOverlay, TranslationInstaller.INSTALLED_MARKER).isFile &&
            !budget.exhausted
        ) {
            for (source in legacyGameDir(roots, gameId).listFiles()?.toList().orEmpty()) {
                if (source.isFile && source.length() > 0L &&
                    PatchInstallPlan.roleOfArchive(source.name) != null
                ) {
                    copyMissing(source, File(currentLanguages, source.name), "languages/${source.name}")
                    if (budget.exhausted) break
                }
            }
        }

        return MigrationResult(gameId, copiedFiles, copiedBytes, skippedExisting, errors)
    }

    fun migrateAll(roots: Roots, gameIds: List<String>): List<MigrationResult> =
        gameIds.map { gameId ->
            runCatching { migrateGame(roots, gameId) }.getOrElse { failure ->
                MigrationResult(
                    gameId,
                    errors = listOf("migration failed: ${failure.javaClass.simpleName}")
                )
            }
        }

    private val migrationStarted = AtomicBoolean(false)

    /**
     * Runs the legacy -> shared migration once per process on a background
     * thread, then records a bounded report (resolved roots, write checks,
     * per-game presence, migration outcomes) into Developer Mode
     * diagnostics. The report is recorded even when nothing moved: it is
     * what answers "where do my saves live?" when something looks missing.
     * Recording itself is a no-op unless Developer Mode has unlocked the
     * diagnostics store.
     */
    @JvmStatic
    fun migrateInBackground(context: Context, gameIds: List<String>) {
        if (!migrationStarted.compareAndSet(false, true)) return
        val appContext = context.applicationContext
        Thread({
            val resolved = roots(appContext)
            val results = migrateAll(resolved, gameIds)
            val lines = statusLines(resolved, gameIds).toMutableList()
            for (result in results) {
                when {
                    result.errors.isNotEmpty() ->
                        lines += "${result.gameId}: migration errors: ${result.errors.joinToString("; ")}"
                    result.changed ->
                        lines += "${result.gameId}: migrated ${result.copiedFiles} file(s), ${result.copiedBytes} byte(s)"
                }
            }
            CrashDiagnostics.recordStorageReport(lines)
        }, "GameStorageMigration").start()
    }

    // ------------------------------------------------------------ diagnostics

    /** Bounded, content-free storage report for Developer Mode diagnostics. */
    fun statusLines(roots: Roots, gameIds: List<String>): List<String> {
        val lines = mutableListOf<String>()
        lines += "storage root: ${roots.sharedRoot.absolutePath} [${roots.kind.name}]"
        lines += "saves root: ${roots.savesRoot.absolutePath}"
        lines += "languages root: ${roots.languagesRoot.absolutePath}"
        lines += "backups root: ${roots.backupsRoot.absolutePath}"
        lines += "write check saves: ${writeCheck(roots.savesRoot)}"
        lines += "write check languages: ${writeCheck(roots.languagesRoot)}"
        for (gameId in gameIds) {
            val currentMarker = File(languagesDirPath(roots, gameId), TranslationInstaller.INSTALLED_MARKER).isFile
            val legacyMarker = File(legacyOverlayDir(roots, gameId), TranslationInstaller.INSTALLED_MARKER).isFile
            val marker = when {
                currentMarker -> "current"
                legacyMarker -> "legacy"
                else -> "none"
            }
            lines += "$gameId: saves legacy=${countFiles(legacySavesDir(roots, gameId))}" +
                " current=${countFiles(savesDirPath(roots, gameId))}" +
                "; overlay legacy=${countFiles(legacyOverlayDir(roots, gameId))}" +
                " current=${countFiles(languagesDirPath(roots, gameId))}" +
                "; marker=$marker"
        }
        return lines
    }

    private fun writeCheck(dir: File): String = try {
        if (!dir.isDirectory && !dir.mkdirs()) {
            "failed"
        } else {
            val probe = File(dir, WRITE_CHECK_NAME)
            probe.writeBytes(byteArrayOf(1))
            val ok = probe.length() == 1L
            probe.delete()
            if (ok) "ok" else "failed"
        }
    } catch (_: Exception) {
        "failed"
    }

    private fun countFiles(dir: File): Int =
        if (!dir.isDirectory) 0 else dir.walkTopDown().count { it.isFile }

    // ---------------------------------------------------------------- copying

    private enum class CopyOutcome { COPIED, SKIPPED_EXISTING, BUDGET_EXHAUSTED, FAILED }

    private class CopyBudget(
        var filesLeft: Int = MAX_MIGRATION_FILES,
        var bytesLeft: Long = MAX_MIGRATION_BYTES,
    ) {
        val exhausted: Boolean get() = filesLeft <= 0 || bytesLeft <= 0
    }

    private fun filesUnder(dir: File): List<File> =
        if (!dir.isDirectory) emptyList() else dir.walkTopDown().filter { it.isFile }.toList()

    private fun copyMissingFile(source: File, dest: File, budget: CopyBudget): CopyOutcome {
        if (dest.exists()) return CopyOutcome.SKIPPED_EXISTING
        val size = source.length()
        if (budget.filesLeft <= 0 || size > budget.bytesLeft) return CopyOutcome.BUDGET_EXHAUSTED
        val parent = dest.parentFile ?: return CopyOutcome.FAILED
        if (!parent.isDirectory && !parent.mkdirs()) return CopyOutcome.FAILED
        // Copy beside the destination and rename into place: a crash or a
        // length mismatch never leaves a half-written file at the real path,
        // and a destination that appeared meanwhile is never overwritten.
        val temp = File(parent, dest.name + MIGRATING_SUFFIX)
        return try {
            source.inputStream().use { input ->
                temp.outputStream().use { output -> input.copyTo(output) }
            }
            if (temp.length() != size || dest.exists() || !temp.renameTo(dest)) {
                temp.delete()
                if (dest.exists()) CopyOutcome.SKIPPED_EXISTING else CopyOutcome.FAILED
            } else {
                budget.filesLeft--
                budget.bytesLeft -= size
                CopyOutcome.COPIED
            }
        } catch (_: Exception) {
            temp.delete()
            CopyOutcome.FAILED
        }
    }
}
