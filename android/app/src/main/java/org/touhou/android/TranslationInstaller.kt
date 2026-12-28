package org.touhou.android

import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipFile

/**
 * Installs translation packages from this launcher's own language
 * repository (see [LanguageRepository] and docs/localization.md).
 *
 * The repository publishes one zip per (language, game) — the upstream
 * Touhou Patch Center (thpatch) thcrap pack for that game, repackaged by
 * CI with its dependency closure merged in. This installer:
 *
 * - downloads the package from this repository's `language-data` branch,
 *   bounded by the exact size the manifest declared;
 * - verifies the SHA-256 of the downloaded bytes against the manifest
 *   before a single entry is extracted (a mismatch is retried like a
 *   truncated transfer, then fails the install — never installed);
 * - extracts only entries this launcher's engines can load verbatim
 *   ([PatchInstallPlan] classification: `.jdiff` diffs and thcrap `.js`
 *   scripts are skipped and counted), converts `musiccmt.js` to the
 *   `musiccmt.txt` TH06/TH07 read, and rejects unsafe entry names;
 * - commits the staged tree into `<languagesRoot>/<gameId>` atomically
 *   (previous pack parked in a backup folder, `.installed` marker last),
 *   so a failure leaves the previously installed patch exactly as it was.
 *
 * TH08 is the one exception: its English presentation pack is compiled by
 * `libth08.so`'s built-in engine ([Th08PatchNative]), not an overlay zip.
 * Everything else — every language, every supported game — goes through
 * here.
 *
 * Blocking calls; callers run on a background thread.
 */
internal class TranslationInstaller(
    /** Root of the private game installs, i.e. `filesDir/games`. */
    private val root: File,
    /** Root of downloaded language packs, i.e. GameStorage's languages root. */
    private val languagesRoot: File,
    /** Where packages are fetched from. Overridden in tests. */
    private val open: (String) -> Fetched = BoundedDownloads::openHttpsUrl,
    /** Pause between download retries, scaled by attempt. Zero in tests. */
    private val retryDelayMs: Long = 500L,
) {

    /** One fetched response body and its declared length (-1 when unknown). */
    data class Fetched(
        val stream: InputStream,
        /** Content-Length as declared by the server, or -1 when absent. */
        val contentLength: Long,
    )

    /** What one install did: files written, entries skipped, patches applied. */
    data class InstallOutcome(
        val installed: List<String>,
        /** Entries skipped because no launcher engine can apply their format. */
        val skippedUnsupported: Int,
        /** Upstream patch ids in the package, dependencies first, root last. */
        val patchIds: List<String>,
    )

    /** Progress reports go to the UI thread via the caller. [bytesTransferred] and
     *  [totalBytes] are -1 when unknown. */
    fun interface Progress {
        fun report(
            message: String,
            bytesTransferred: Long,
            totalBytes: Long
        )
    }

    /**
     * Downloads the manifest's package for one language/game from
     * [baseUrl] (the release base that served the manifest), verifies it,
     * and installs it via [installPackage]. The temporary zip is always
     * removed afterwards, success or failure.
     */
    fun downloadAndInstallPackage(
        gameId: String,
        baseUrl: String,
        pkg: LanguageRepository.PackageEntry,
        languageCode: String,
        progress: Progress = Progress { _, _, _ -> },
    ): InstallOutcome {
        val gameDir = File(root, gameId)
        if (!gameDir.isDirectory) throw IOException("Import $gameId before installing a translation")
        val langDir = File(languagesRoot, gameId)
        if (!langDir.isDirectory && !langDir.mkdirs()) {
            throw IOException("Could not create languages folder for $gameId")
        }
        val tempZip = File(langDir, ".incoming-${pkg.file}")
        try {
            downloadToFile(
                url = "${baseUrl.trimEnd('/')}/${pkg.file}",
                dest = tempZip,
                label = pkg.file,
                expectedSha256 = pkg.sha256,
                expectedSize = pkg.sizeBytes,
                progress = progress,
            )
            return installPackage(gameId, languageCode, tempZip, pkg.sha256, pkg.patches, progress)
        } finally {
            if (tempZip.exists()) tempZip.delete()
        }
    }

    /**
     * Verifies and installs an already-downloaded package [zipFile].
     *
     * The file's SHA-256 must match [expectedSha256] (from the repository
     * manifest) before any entry is read. Entries land in
     * `<langDir>/.lang-staging/` first (archives at its root, loose files
     * under its `thpatch/`); only when every loadable entry is staged does
     * the commit swap the staged tree into place and write the `.installed`
     * marker. `musiccmt.js` is converted to `musiccmt.txt` beside it.
     * A failure at any point leaves the previously installed patch (or
     * none) exactly as it was.
     */
    fun installPackage(
        gameId: String,
        languageCode: String,
        zipFile: File,
        expectedSha256: String,
        upstreamPatches: List<String>,
        progress: Progress = Progress { _, _, _ -> },
    ): InstallOutcome {
        val gameDir = File(root, gameId)
        if (!gameDir.isDirectory) throw IOException("Import $gameId before installing a translation")
        val langDir = File(languagesRoot, gameId)
        // Archive spellings already on disk win (the engine must find one
        // archive per role), whether they sit in the game folder (a legacy
        // install) or in the languages folder (a current one).
        val existing = (gameDir.listFiles()?.toList().orEmpty() + langDir.listFiles()?.toList().orEmpty())
            .map { it.name }

        // Verify before extracting anything: the zip on disk must be the
        // zip the manifest promised, byte for byte. A mismatch means
        // corruption or tampering — refuse, install nothing.
        val actualSha256 = LanguageRepository.sha256HexOfFile(zipFile)
        if (!LanguageRepository.hashesEqual(actualSha256, expectedSha256)) {
            throw IOException(
                "Checksum mismatch for ${zipFile.name}: expected SHA-256 " +
                    "${expectedSha256.lowercase()} but computed $actualSha256"
            )
        }

        val rootPatchId = upstreamPatches.lastOrNull()?.takeIf { it.isNotBlank() } ?: languageCode
        val dependencyIds = upstreamPatches.dropLast(1).filter { it.isNotBlank() }

        val stagingRoot = File(langDir, STAGING_DIR_NAME)
        stagingRoot.deleteRecursively()
        if (!stagingRoot.mkdirs()) {
            throw IOException("Could not create staging folder ${stagingRoot.name}")
        }
        val stagedOverlay = File(stagingRoot, OVERLAY_DIR_NAME)
        if (!stagedOverlay.mkdirs()) {
            throw IOException("Could not create staging folder ${stagedOverlay.name}")
        }
        val installed = mutableListOf<String>()
        val stagedArchives = mutableListOf<String>()
        var skippedUnsupported = 0
        try {
            ZipFile(zipFile).use { archive ->
                val entries = archive.entries().toList()
                if (entries.size > MAX_PACKAGE_ENTRIES) {
                    throw IOException(
                        "Package has ${entries.size} entries, over the $MAX_PACKAGE_ENTRIES limit"
                    )
                }
                // Classify every entry before writing a byte: aggregate
                // progress is only honest when every loadable entry's size
                // is known, and an unsafe name must fail the whole install
                // rather than be silently dropped.
                data class Planned(val entry: ZipEntry, val archiveName: String?, val rel: String?)

                val plans = mutableListOf<Planned>()
                var totalBytes = 0L
                var sizesKnown = true
                for (entry in entries) {
                    if (entry.isDirectory) continue
                    val name = entry.name
                    if (!isSafeZipEntryName(name)) {
                        throw IOException("Package contains an unsafe entry name: $name")
                    }
                    val archiveName = PatchInstallPlan.installedNameFor(gameId, name, existing)
                    val rel = if (archiveName == null) {
                        PatchInstallPlan.overlayRelativePath(gameId, name)
                    } else {
                        null
                    }
                    if (archiveName == null && rel == null) continue // not this game's file
                    if (rel != null &&
                        PatchInstallPlan.overlayKindOf(gameId, rel) == PatchInstallPlan.OverlayKind.UNSUPPORTED
                    ) {
                        skippedUnsupported++
                        continue
                    }
                    if (entry.size > MAX_ASSET_BYTES) {
                        throw IOException(
                            "Package entry $name is larger than the $MAX_ASSET_BYTES byte limit"
                        )
                    }
                    if (entry.size < 0) sizesKnown = false else totalBytes += entry.size
                    plans += Planned(entry, archiveName, rel)
                }
                if (!sizesKnown) totalBytes = -1L
                if (plans.isEmpty()) {
                    throw IOException(scriptsOnlyMessage(languageCode, skippedUnsupported))
                }

                var completedBytes = 0L
                var extractedBytes = 0L
                plans.forEachIndexed { index, plan ->
                    val label = plan.archiveName ?: plan.rel!!.substringAfterLast('/')
                    val step = "Installing $label (${index + 1}/${plans.size})"
                    progress.report(
                        step,
                        if (totalBytes >= 0) completedBytes else -1L,
                        totalBytes,
                    )
                    val bytes = archive.getInputStream(plan.entry).use { input ->
                        readBounded(
                            input,
                            MAX_ASSET_BYTES,
                            if (plan.entry.size >= 0) plan.entry.size else -1L,
                            requireNonEmpty = true,
                        ) { transferred, _ ->
                            if (totalBytes >= 0) {
                                progress.report(step, completedBytes + transferred, totalBytes)
                            }
                        }
                    }
                    extractedBytes += bytes.size
                    if (extractedBytes > MAX_PACKAGE_BYTES) {
                        throw IOException(
                            "Package expands past the $MAX_PACKAGE_BYTES byte limit"
                        )
                    }
                    completedBytes += bytes.size
                    if (plan.archiveName != null) {
                        writeAtomically(stagingRoot, File(stagingRoot, plan.archiveName), bytes)
                        installed += plan.archiveName
                        stagedArchives += plan.archiveName
                    } else {
                        val rel = plan.rel!!
                        val target = File(stagedOverlay, rel)
                        val parent = target.parentFile ?: stagedOverlay
                        if (!parent.isDirectory && !parent.mkdirs()) {
                            throw IOException("Could not create patch folder ${parent.name}")
                        }
                        writeAtomically(parent, target, bytes)
                        installed += rel

                        if (rel.equals("musiccmt.js", ignoreCase = true)) {
                            convertMusicCmtJsonToTxt(bytes.toString(Charsets.UTF_8))?.let { txt ->
                                writeAtomically(
                                    stagedOverlay,
                                    File(stagedOverlay, "musiccmt.txt"),
                                    txt.toByteArray(Charsets.UTF_8),
                                )
                            }
                        }
                    }
                }
            }
            commitStaged(
                langDir, stagingRoot, stagedOverlay, stagedArchives,
                rootPatchId, dependencyIds, installed.size, skippedUnsupported,
                expectedSha256.lowercase(),
            )
        } catch (failure: Exception) {
            stagingRoot.deleteRecursively()
            throw failure
        }
        stagingRoot.deleteRecursively()
        return InstallOutcome(installed, skippedUnsupported, upstreamPatches)
    }

    private fun scriptsOnlyMessage(languageCode: String, skippedUnsupported: Int): String {
        val name = TranslationLanguages.displayName(languageCode)
        return if (skippedUnsupported > 0) {
            "$name ships no files this game can load ($skippedUnsupported entries use " +
                "thcrap patch formats this launcher cannot apply yet)"
        } else {
            "$name ships no files this game can load"
        }
    }

    /**
     * Streams one package to [dest], bounded by the manifest's declared
     * size and verified against its SHA-256. Recoverable failures
     * (transport, truncation, 5xx/429, checksum mismatch) are retried up
     * to [MAX_DOWNLOAD_ATTEMPTS]; a definitive answer (404) is not.
     */
    private fun downloadToFile(
        url: String,
        dest: File,
        label: String,
        expectedSha256: String,
        expectedSize: Long,
        progress: Progress,
    ) {
        var attempt = 0
        var lastFailure: IOException? = null
        while (attempt < MAX_DOWNLOAD_ATTEMPTS) {
            attempt++
            try {
                val fetched = open(url)
                val digest = MessageDigest.getInstance("SHA-256")
                var transferred = 0L
                fetched.stream.use { input ->
                    dest.outputStream().use { output ->
                        val buffer = ByteArray(32 * 1024)
                        while (true) {
                            val read = input.read(buffer)
                            if (read < 0) break
                            if (read == 0) continue
                            transferred += read
                            if (transferred > expectedSize) {
                                throw IOException(
                                    "Package is larger than the $expectedSize bytes " +
                                        "declared in the language manifest"
                                )
                            }
                            digest.update(buffer, 0, read)
                            output.write(buffer, 0, read)
                            progress.report("Downloading $label", transferred, expectedSize)
                        }
                    }
                }
                if (fetched.contentLength >= 0 && transferred != fetched.contentLength) {
                    throw IOException(
                        "Download truncated: expected ${fetched.contentLength} bytes " +
                            "but received $transferred"
                    )
                }
                val actual = digest.digest().joinToString("") { "%02x".format(it) }
                if (!LanguageRepository.hashesEqual(actual, expectedSha256)) {
                    throw IOException(
                        "Checksum mismatch for $label: expected SHA-256 " +
                            "${expectedSha256.lowercase()} but computed $actual"
                    )
                }
                return
            } catch (failure: IOException) {
                lastFailure = failure
                if (attempt >= MAX_DOWNLOAD_ATTEMPTS || !BoundedDownloads.isRetryable(failure)) {
                    throw failure
                }
                sleepBeforeRetry(attempt)
            }
        }
        throw lastFailure ?: IOException("Could not download $label")
    }

    private fun sleepBeforeRetry(attempt: Int) {
        val delay = retryDelayMs * attempt
        if (delay > 0) {
            try {
                Thread.sleep(delay)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
            }
        }
    }

    /**
     * Whether a zip entry name is safe to turn into a path under staging:
     * relative, forward-slash separated, no empty/dot/dot-dot segments and
     * no control characters. Anything else fails the install — a hostile
     * or corrupt package must never write outside the staging folder.
     */
    private fun isSafeZipEntryName(name: String): Boolean {
        if (name.isEmpty() || name.contains('\\') || name.startsWith('/')) return false
        if (name.any { it.code < 0x20 }) return false
        return name.split('/').none { it.isEmpty() || it == "." || it == ".." }
    }

    /**
     * Swap staged downloads into the per-game languages folder [langDir].
     * The folder root IS the pack root (loose overlay files and TH06
     * archives sit beside the marker), so the previous pack's entries ride
     * to a backup folder first and the new entries move in; the marker is
     * dropped before anything moves and rewritten last, so a failure — or
     * a process death mid-commit — reads as "not installed" rather than a
     * half-swapped pack, and a caught failure puts the backup back.
     */
    private fun commitStaged(
        langDir: File,
        stagingRoot: File,
        stagedOverlay: File,
        stagedArchives: List<String>,
        rootPatchId: String,
        dependencyIds: List<String>,
        fileCount: Int,
        skippedUnsupported: Int,
        sourceSha256: String?,
    ) {
        val overlayRoot = langDir
        val backup = File(langDir, OVERLAY_BACKUP_NAME)
        backup.deleteRecursively()
        val installedEntries = mutableListOf<String>()
        var displaced = false
        try {
            if (!overlayRoot.isDirectory && !overlayRoot.mkdirs()) {
                throw IOException("Could not create patch folder ${overlayRoot.name}")
            }
            displaced = true
            File(overlayRoot, INSTALLED_MARKER).delete()
            if (!backup.mkdirs()) {
                throw IOException("Could not create patch backup folder ${backup.name}")
            }
            // Every current pack entry — loose files, their subfolders, and
            // TH06 archives alike — moves to backup under its own name, so
            // the new pack replaces the old set wholesale instead of
            // merging into it. The staging folder itself stays put.
            for (entry in overlayRoot.listFiles()?.toList().orEmpty()) {
                if (entry.name == stagingRoot.name || entry.name == backup.name) continue
                if (!entry.renameTo(File(backup, entry.name))) {
                    throw IOException("Could not replace the previous patch folder")
                }
            }
            if (stagedOverlay.isDirectory) {
                for (entry in stagedOverlay.listFiles()?.toList().orEmpty()) {
                    if (!entry.renameTo(File(overlayRoot, entry.name))) {
                        throw IOException("Could not install the patch folder")
                    }
                    installedEntries += entry.name
                }
            }
            for (archiveName in stagedArchives) {
                val staged = File(stagingRoot, archiveName)
                if (!staged.renameTo(File(overlayRoot, archiveName))) {
                    throw IOException("Could not install $archiveName")
                }
                installedEntries += archiveName
            }
            val marker = buildString {
                append("patch=").append(rootPatchId).append('\n')
                append("deps=").append(dependencyIds.joinToString(",")).append('\n')
                append("files=").append(fileCount).append('\n')
                append("skipped=").append(skippedUnsupported).append('\n')
                if (sourceSha256 != null) {
                    append("source=language-repository").append('\n')
                    append("sha256=").append(sourceSha256).append('\n')
                }
            }
            writeAtomically(overlayRoot, File(overlayRoot, INSTALLED_MARKER), marker.toByteArray(Charsets.UTF_8))
        } catch (failure: Exception) {
            var restored = false
            if (displaced) {
                // Remove only what this commit moved in, then put the
                // previous pack back; entries never displaced stay untouched.
                for (name in installedEntries) {
                    File(overlayRoot, name).deleteRecursively()
                }
                restored = backup.listFiles()?.toList().orEmpty().all { it.renameTo(File(overlayRoot, it.name)) }
            } else {
                restored = true
            }
            if (!restored) {
                File(overlayRoot, INSTALLED_MARKER).delete()
            }
            throw failure
        } finally {
            backup.deleteRecursively()
        }
    }

    private fun writeAtomically(parentDir: File, target: File, bytes: ByteArray) {
        val temp = File(parentDir, ".incoming-${target.name}")
        try {
            temp.writeBytes(bytes)
            // Same-filesystem rename replaces the target atomically; the
            // delete+rename fallback is only for filesystems that refuse it.
            if (!temp.renameTo(target)) {
                if (target.exists() && !target.delete()) {
                    throw IOException("Could not replace ${target.name}")
                }
                if (!temp.renameTo(target)) {
                    throw IOException("Could not replace ${target.name}")
                }
            }
        } finally {
            if (temp.exists()) temp.delete()
        }
    }

    /**
     * Reads [input] with a hard byte cap and truncation detection. The
     * implementation lives in [BoundedDownloads] (shared with the manifest
     * fetcher); this delegate keeps the installer's own surface stable.
     */
    internal fun readBounded(
        input: InputStream,
        maxBytes: Long,
        expectedLength: Long = -1L,
        requireNonEmpty: Boolean = false,
        onProgress: ((transferred: Long, total: Long) -> Unit)? = null
    ): ByteArray = BoundedDownloads.readBounded(
        input, maxBytes, expectedLength, requireNonEmpty, onProgress,
    )

    companion object {
        const val OVERLAY_DIR_NAME = "thpatch"
        const val INSTALLED_MARKER = ".installed"
        /** Staging folder downloads land in before the atomic commit. */
        const val STAGING_DIR_NAME = ".lang-staging"
        /** Previous overlay parked here while a commit swaps trees. */
        const val OVERLAY_BACKUP_NAME = ".thpatch-old"
        /** Default language code: English. */
        const val DEFAULT_LANGUAGE = "lang_en"

        /**
         * One extracted package entry. The largest legitimate entry is a
         * TH06 archive replacement of a few MiB, so this cap leaves ample
         * room while still failing an entry that never ends.
         */
        const val MAX_ASSET_BYTES = 64L * 1024L * 1024L

        /** Entries per package; the largest upstream pack lists a few thousand. */
        const val MAX_PACKAGE_ENTRIES = 20_000

        /** Total extracted bytes per package (mirrors the storage budgets). */
        const val MAX_PACKAGE_BYTES = 512L * 1024L * 1024L

        /**
         * Download attempts per package before an install gives up. Retries
         * cover recoverable failures only (transport, truncation, 5xx/429,
         * checksum mismatch); a package that never verifies fails the
         * install rather than being installed unverified.
         */
        const val MAX_DOWNLOAD_ATTEMPTS = 3

        /**
         * Converts thpatch's `musiccmt.js` (`{"1": ["@", "line1", ...], ...}`) into
         * the `@`-delimited `musiccmt.txt` format read by TH06 and TH07.
         */
        internal fun convertMusicCmtJsonToTxt(jsonText: String): String? = runCatching {
            val obj = JSONObject(jsonText)
            val numericKeys = mutableListOf<Int>()
            val iter = obj.keys()
            while (iter.hasNext()) {
                iter.next().toIntOrNull()?.let(numericKeys::add)
            }
            numericKeys.sort()
            if (numericKeys.isEmpty()) return null
            val out = StringBuilder()
            for (track in numericKeys) {
                val arr = obj.optJSONArray(track.toString()) ?: continue
                for (i in 0 until arr.length()) {
                    out.append(arr.optString(i, "")).append("\r\n")
                }
            }
            out.toString().takeIf { it.isNotBlank() }
        }.getOrNull()
    }
}
