package org.touhou.android

import android.os.Handler
import android.os.Looper
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * Fetches translation patches from Touhou Patch Center (`https://srv.thpatch.net`)
 * over HTTPS and installs them into a game's private storage directory.
 *
 * Supports every language thcrap publishes — not just English/Spanish/French.
 * The list of available languages is discovered at runtime by probing known
 * language codes against the patch center server.
 *
 * - Real Touhou Patch Center serves `lang_XX` directly at `https://srv.thpatch.net/lang_XX/`
 *   with `patch.js`, `files.js`, and per-game folders (`th06/`, `th07/`, `th08/`).
 * - Loose patch files download into `<languagesRoot>/<gameId>/.lang-staging/`
 *   and are committed only when every file (declared dependencies included)
 *   arrived complete at its declared length; `musiccmt.js` is converted to
 *   `musiccmt.txt` beside it. Committed packs — overlay files, TH06
 *   translated archives, the `.installed` marker — live at the root of that
 *   per-game languages folder, which the engines probe before the game data.
 * - `.jdiff` diffs and thcrap `.js` scripts are skipped and counted: they
 *   need thcrap's hook engine, which no launcher engine implements.
 * - For TH08, [MainActivity] invokes `Th08PatchNative.installEnglish` so
 *   `libth08.so`'s built-in `th08-thcrap` engine builds the complete native pack.
 */
internal class TranslationInstaller(
    /** Root of the private game installs, i.e. `filesDir/games`. */
    private val root: File,
    /** Root of downloaded language packs, i.e. GameStorage's languages root. */
    private val languagesRoot: File,
    /** Language code for the patch, e.g. "lang_en", "lang_es". Defaults to English. */
    private val language: String = DEFAULT_LANGUAGE,
    /** Where patch content is fetched from. Overridden in tests. */
    private val baseUrl: String = DEFAULT_BASE_URL,
    private val open: (String) -> Fetched = ::openUrl,

    /** HTTP status probe for language discovery (HEAD). Overridden in tests. */
    private val headProbe: (String) -> Int = ::headStatusCode,
    /** Main-thread handler for progress callbacks. Defaults to the UI looper. */
    private val mainHandler: Handler = Handler(Looper.getMainLooper()),
    /** Pause between download retries, scaled by attempt. Zero in tests. */
    private val retryDelayMs: Long = 500L,
) {

    /** Background executor for language discovery + downloads. Single thread avoids
     *  race conditions on the server and keeps downloads serialized. */
    private val backgroundExecutor: ExecutorService = Executors.newSingleThreadExecutor()

    /** Listing entry a patch is offered by. */
    data class Offer(
        val repository: String,
        val patchId: String,
        val title: String,
        val supported: Boolean
    )

    /** One fetched response body and its declared length (-1 when unknown). */
    data class Fetched(
        val stream: InputStream,
        /** Content-Length as declared by the server, or -1 when absent. */
        val contentLength: Long,
    )

    /** What one [install] did: files written, entries skipped, patches applied. */
    data class InstallOutcome(
        val installed: List<String>,
        /** Entries skipped because no launcher engine can apply their format. */
        val skippedUnsupported: Int,
        /** Patch ids installed, root patch first, then its dependencies. */
        val patchIds: List<String>,
    )

    /** Progress reports go to the UI thread via the caller. [bytesTransferred] and
     *  [totalBytes] are -1 when unknown (e.g. during language discovery or patch.js
     *  parsing, before content-length is known). */
    fun interface Progress {
        fun report(
            message: String,
            bytesTransferred: Long,
            totalBytes: Long
        )
    }

    /** Shut down the background executor when the installer is no longer needed. */
    fun shutdown() {
        backgroundExecutor.shutdown()
    }

    /**
     * Discovers which language patches exist on the thcrap server by probing
     * known language codes. Returns language codes (e.g. "lang_en", "lang_es")
     * whose `patch.js` is readable on the server.
     *
     * Runs on the background executor; the result is posted to [callback] on the
     * main thread. Returns immediately.
     */
    fun discoverAvailableLanguages(callback: (List<String>, String?) -> Unit) {
        backgroundExecutor.submit {
            val found = mutableListOf<String>()
            var transportFailures = 0
            var reachable = 0
            for (code in KNOWN_LANGUAGE_CODES) {
                val probeUrl = "$baseUrl/$code/patch.js"
                try {
                    if (headProbe(probeUrl) in 200..299) {
                        found += code
                    }
                    // Any HTTP answer (even 404) proves the server is reachable.
                    reachable++
                } catch (_: Exception) {
                    // Transport-level failure (offline, DNS, timeout): the
                    // language may well exist — only the question failed.
                    transportFailures++
                }
            }
            // Distinguish "server answered with 404s" from "could not reach
            // the server at all": offline used to look identical to a short
            // catalogue, with English force-added either way.
            val error = if (reachable == 0 && transportFailures > 0) {
                "Could not reach Touhou Patch Center. Showing the languages this build knows."
            } else {
                null
            }
            // Always include English as a fallback even if the probe missed it.
            if (!found.contains(DEFAULT_LANGUAGE)) found.add(0, DEFAULT_LANGUAGE)
            found.sort()
            mainHandler.post { callback(found, error) }
        }
    }

    /**
     * Discovers full patch metadata for every candidate language by reading
     * each candidate's `patch.js` manifest: the patch id, its human title,
     * the games it declares support for, and its dependencies.
     *
     * This is the source of truth for per-game availability: a language is
     * only offered for a game when its own manifest lists that game (or is
     * silent, which upstream treats as all games). The candidate codes are a
     * probe list, not a gate — anything the server actually publishes under
     * one of them is reported back with whatever metadata it declares, and
     * [TranslationLanguages.displayName] names codes this build has never
     * heard of. Runs on the background executor; callback on the main thread.
     */
    fun discoverLanguageMetadata(callback: (List<ThcrapPatch>) -> Unit) {
        backgroundExecutor.submit {
            val codes = (TranslationLanguages.catalogue + EXTRA_CANDIDATE_CODES).distinct()
            val found = mutableListOf<ThcrapPatch>()
            for (code in codes) {
                try {
                    val manifest = ThcrapPatch.parse("", code, readText("$baseUrl/$code/patch.js"))
                    if (manifest != null) found += manifest
                } catch (_: Exception) {
                    // Not published under this code, or offline: skip quietly.
                    // The caller keeps showing the known catalogue.
                }
            }
            mainHandler.post { callback(found) }
        }
    }

    /**
     * Patches published for one game in [language].
     *
     * Checks Touhou Patch Center's live root layout (`lang_XX`) first, then legacy
     * repository-prefixed paths (`thpatch/lang_XX`, `nmlgc/base_tsa`).
     */
    fun offersFor(gameId: String): List<Offer> {
        if (!PatchInstallPlan.supportedFor(gameId)) return emptyList()
        val offers = mutableListOf<Offer>()
        val seenPatchIds = mutableSetOf<String>()
        var firstFailure: Throwable? = null
        for ((repository, patchId) in catalogueFor(language)) {
            if (patchId in seenPatchIds) continue
            val patch = try {
                patch(repository, patchId)
            } catch (failure: Exception) {
                if (firstFailure == null) firstFailure = failure
                continue
            }
            if (!patch.supports(gameId)) continue
            seenPatchIds += patch.id
            offers += Offer(repository, patch.id, patch.title, supported = true)
        }
        if (offers.isEmpty() && firstFailure != null) {
            // Nothing at all could be read: offline (or a captive portal)
            // must not masquerade as "this language has no patch for you".
            throw IOException(
                "Could not read any patch manifest from Touhou Patch Center (${firstFailure?.message ?: "network error"})",
                firstFailure
            )
        }
        return offers
    }

    /** Reads one patch manifest and, when the manifest omits `files`, resolves `files.js`. */
    fun patch(repository: String, patchId: String): ThcrapPatch {
        val prefix = remotePrefix(repository, patchId)
        val manifest = ThcrapPatch.parse(repository, patchId, readText("${prefix}patch.js"))
            ?: throw IOException("${prefix.trimEnd('/')} has no readable patch.js")
        if (manifest.files != null) return manifest
        val detailed = patchFilesDetailed(prefix) ?: return manifest
        return manifest.withFiles(detailed.keys.toList(), detailed)
    }

    private fun patchFilesDetailed(prefix: String): Map<String, FileIntegrity>? {
        val text = try {
            readText("${prefix}files.js")
        } catch (missing: IOException) {
            return null
        }
        return ThcrapPatch.parseFileListDetailed(text)
    }

    /**
     * Downloads [patch] — and every patch it declares as a dependency —
     * into `<languagesRoot>/<gameId>` and commits the set atomically.
     *
     * Everything lands in `<langDir>/.lang-staging/` first (archives at its
     * root, loose files under its `thpatch/`). Only when every file arrived
     * complete at its declared length does the commit swap the staged tree
     * into place and write the `.installed` marker. A failure at any point
     * leaves the previously installed patch (or none) exactly as it was,
     * and the marker is removed whenever the commit displaced it.
     *
     * Progress is reported per file; when the server declares a
     * Content-Length it is passed through as the total.
     */
    fun install(gameId: String, patch: ThcrapPatch, progress: Progress = Progress { _, _, _ -> }): InstallOutcome {
        val gameDir = File(root, gameId)
        if (!gameDir.isDirectory) throw IOException("Import $gameId before installing a translation")
        val langDir = File(languagesRoot, gameId)
        // Archive spellings already on disk win (the engine must find one
        // archive per role), whether they sit in the game folder (a legacy
        // install) or in the languages folder (a current one).
        val existing = (gameDir.listFiles()?.toList().orEmpty() + langDir.listFiles()?.toList().orEmpty())
            .map { it.name }

        // Resolve the whole dependency tree before touching disk: a missing
        // dependency (e.g. `nmlgc/base_tsa`, whose sprites the language pack
        // diffs against) must abort the install, not silently ship it alone.
        val tree = patchTree(patch)
        val plans = tree.map { member ->
            Triple(
                member,
                PatchInstallPlan.installableFiles(gameId, member),
                PatchInstallPlan.unsupportedFiles(gameId, member)
            )
        }
        val totalInstallable = plans.sumOf { it.second.size }
        val totalSkipped = plans.sumOf { it.third.size }
        if (totalInstallable == 0) {
            throw IOException(
                if (!PatchInstallPlan.supportedFor(gameId)) {
                    "$gameId cannot be translated by replacing data files"
                } else if (totalSkipped > 0) {
                    "${patch.title} ships no files this game can load ($totalSkipped entries use thcrap patch formats this launcher cannot apply yet)"
                } else {
                    "${patch.title} ships no files this game can load"
                }
            )
        }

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
        // Aggregate progress is only honest when every file's size is
        // published: files.js gives `[size, crc32]` for some entries and a
        // bare CRC32 for others, so the total is the sum when it is fully
        // known and unknown (-1) otherwise — never a guess dressed as a %.
        val totalBytes: Long = if (plans.all { (member, files, _) ->
                files.all { member.integrityOf(it)?.size != null }
            }) {
            plans.sumOf { (member, files, _) -> files.sumOf { member.integrityOf(it)!!.size!! } }
        } else {
            -1L
        }
        try {
            var downloaded = 0
            var completedBytes = 0L
            for ((member, files, _) in plans) {
                for (path in files) {
                    downloaded++
                    val archiveName = PatchInstallPlan.installedNameFor(gameId, path, existing)
                    if (archiveName != null) {
                        progress.report(
                            "Downloading $archiveName ($downloaded/$totalInstallable)",
                            if (totalBytes >= 0) completedBytes else -1L,
                            totalBytes,
                        )
                        val bytes = readVerified(member, path, requireNonEmpty = true) { transferred, total ->
                            if (totalBytes >= 0) {
                                progress.report("Downloading $archiveName ($downloaded/$totalInstallable)", completedBytes + transferred, totalBytes)
                            } else {
                                progress.report("Downloading $archiveName ($downloaded/$totalInstallable)", transferred, total)
                            }
                        }
                        completedBytes += bytes.size
                        writeAtomically(stagingRoot, File(stagingRoot, archiveName), bytes)
                        installed += archiveName
                        stagedArchives += archiveName
                    } else {
                        val rel = PatchInstallPlan.overlayRelativePath(gameId, path) ?: continue
                        val shortName = rel.substringAfterLast('/')
                        progress.report(
                            "Downloading $shortName ($downloaded/$totalInstallable)",
                            if (totalBytes >= 0) completedBytes else -1L,
                            totalBytes,
                        )
                        val bytes = readVerified(member, path, requireNonEmpty = true) { transferred, total ->
                            if (totalBytes >= 0) {
                                progress.report("Downloading $shortName ($downloaded/$totalInstallable)", completedBytes + transferred, totalBytes)
                            } else {
                                progress.report("Downloading $shortName ($downloaded/$totalInstallable)", transferred, total)
                            }
                        }
                        completedBytes += bytes.size
                        val target = File(stagedOverlay, rel)
                        val parent = target.parentFile ?: stagedOverlay
                        if (!parent.isDirectory && !parent.mkdirs()) {
                            throw IOException("Could not create patch folder ${parent.name}")
                        }
                        writeAtomically(parent, target, bytes)
                        installed += rel

                        if (rel.equals("musiccmt.js", ignoreCase = true)) {
                            convertMusicCmtJsonToTxt(bytes.toString(Charsets.UTF_8))?.let { txt ->
                                writeAtomically(stagedOverlay, File(stagedOverlay, "musiccmt.txt"), txt.toByteArray(Charsets.UTF_8))
                            }
                        }
                    }
                }
            }
            commitStaged(langDir, stagingRoot, stagedOverlay, stagedArchives, tree, installed.size, totalSkipped, patch.id)
        } catch (failure: Exception) {
            stagingRoot.deleteRecursively()
            throw failure
        }
        stagingRoot.deleteRecursively()
        return InstallOutcome(installed, totalSkipped, tree.map { it.id })
    }

    /**
     * [patch] plus every patch it (transitively) depends on, in declared
     * order, cycles cut. Dependency ids are `repository/patch`
     * (`nmlgc/base_tsa`); a bare id inherits the parent's repository. Any
     * fetch failure propagates before a byte is written to the game folder.
     */
    private fun patchTree(patch: ThcrapPatch): List<ThcrapPatch> {
        val ordered = mutableListOf<ThcrapPatch>()
        val seen = mutableSetOf<String>()
        fun visit(member: ThcrapPatch) {
            if (!seen.add("${member.repository}/${member.id}")) return
            ordered += member
            for (dependency in member.dependencies) {
                val slash = dependency.indexOf('/')
                val repository = if (slash >= 0) dependency.substring(0, slash) else member.repository
                val dependencyId = if (slash >= 0) dependency.substring(slash + 1) else dependency
                if (dependencyId.isBlank()) continue
                visit(resolveDependency(repository, dependencyId))
            }
        }
        visit(patch)
        return ordered
    }

    /**
     * Fetch one declared dependency's manifest. Touhou Patch Center's layout
     * is flat — `nmlgc/base_tsa` lives at `/base_tsa/` (its own manifest
     * `servers` list says so) — so the bare id is tried first, then the
     * repository-prefixed path mirrors use. A dependency whose manifest
     * cannot be read at all aborts the install: its files are part of what
     * the language patch diffs against. A readable manifest with no
     * `files.js` listing (base_tsa today) simply contributes no files.
     */
    private fun resolveDependency(repository: String, dependencyId: String): ThcrapPatch {
        val flatFailure = try {
            return patch("", dependencyId)
        } catch (failure: Exception) {
            failure
        }
        if (repository.isEmpty()) throw flatFailure
        return try {
            patch(repository, dependencyId)
        } catch (_: Exception) {
            throw IOException(
                "Could not fetch dependency $repository/$dependencyId: ${flatFailure.message}",
                flatFailure
            )
        }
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
        tree: List<ThcrapPatch>,
        fileCount: Int,
        skippedUnsupported: Int,
        rootPatchId: String,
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
                append("deps=").append(tree.drop(1).joinToString(",") { it.id }).append('\n')
                append("files=").append(fileCount).append('\n')
                append("skipped=").append(skippedUnsupported).append('\n')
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

    /** Remote directory a patch's files live in. */
    private val ThcrapPatch.pathPrefix: String
        get() = remotePrefix(repository, id)

    private fun remotePrefix(repository: String, patchId: String): String =
        if (repository.isEmpty()) "$patchId/" else "$repository/$patchId/"

    private fun read(
        path: String,
        maxBytes: Long = MAX_ASSET_BYTES,
        requireNonEmpty: Boolean = false,
        onProgress: ((transferred: Long, total: Long) -> Unit)? = null
    ): ByteArray {
        var attempt = 0
        while (true) {
            attempt++
            try {
                val fetched = open("$baseUrl/$path")
                return fetched.stream.use { input ->
                    readBounded(input, maxBytes, fetched.contentLength, requireNonEmpty, onProgress)
                }
            } catch (failure: IOException) {
                if (attempt >= MAX_DOWNLOAD_ATTEMPTS || !isRetryable(failure)) throw failure
                sleepBeforeRetry(attempt)
            }
        }
    }

    /**
     * Downloads one patch asset and verifies it against the integrity
     * `files.js` published for it (declared size and/or unsigned CRC32).
     * A mismatch is treated like a truncated transfer — the download is
     * retried, and only after the last attempt does the install fail, with
     * nothing committed. Files the listing gave no integrity for are
     * accepted on length alone, exactly as before.
     */
    private fun readVerified(
        member: ThcrapPatch,
        path: String,
        requireNonEmpty: Boolean = false,
        onProgress: ((transferred: Long, total: Long) -> Unit)? = null,
    ): ByteArray {
        val expected = member.integrityOf(path)
        var attempt = 0
        var lastFailure: IOException? = null
        while (attempt < MAX_DOWNLOAD_ATTEMPTS) {
            attempt++
            val bytes = read("${member.pathPrefix}$path", requireNonEmpty = requireNonEmpty, onProgress = onProgress)
            if (expected == null) return bytes
            val mismatch = integrityMismatch(expected, bytes)
            if (mismatch == null) return bytes
            lastFailure = IOException("Checksum mismatch for $path: $mismatch")
            if (attempt < MAX_DOWNLOAD_ATTEMPTS) sleepBeforeRetry(attempt)
        }
        throw lastFailure ?: IOException("Could not download $path")
    }

    /** Why [bytes] disagrees with [expected], or null when it matches. */
    internal fun integrityMismatch(expected: FileIntegrity, bytes: ByteArray): String? {
        if (expected.size != null && bytes.size.toLong() != expected.size) {
            return "expected ${expected.size} bytes but received ${bytes.size}"
        }
        if (expected.crc32 != null) {
            val crc = java.util.zip.CRC32()
            crc.update(bytes)
            if (crc.value != expected.crc32) {
                return "expected CRC32 ${expected.crc32} but computed ${crc.value}"
            }
        }
        return null
    }

    /**
     * Whether a failed download is worth retrying: transport errors,
     * truncations and 5xx/429 answers are; a definitive 4xx (missing file)
     * is not — retrying a 404 only delays the honest error.
     */
    private fun isRetryable(failure: IOException): Boolean {
        val message = failure.message ?: return true
        if (!message.startsWith("HTTP ")) return true
        val code = message.removePrefix("HTTP ").takeWhile { it.isDigit() }.toIntOrNull() ?: return true
        return code == 429 || code in 500..599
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
     * Reads [input] in 8 KiB chunks, reporting progress with the server's
     * declared [expectedLength] as the total when known (-1 when absent).
     * The body is buffered because a patch file is written in one atomic
     * step on install, so the cap has to be enforced while reading rather
     * than from a header the server chooses.
     *
     * A body shorter than its declared length is a truncated download, not
     * a complete file: HTTP stacks report a clean EOF for a connection
     * dropped mid-body, so without this check an interrupted transfer was
     * written to disk as if complete. An empty body is likewise refused
     * for assets when [requireNonEmpty] is set.
     */
    internal fun readBounded(
        input: InputStream,
        maxBytes: Long,
        expectedLength: Long = -1L,
        requireNonEmpty: Boolean = false,
        onProgress: ((transferred: Long, total: Long) -> Unit)? = null
    ): ByteArray {
        val buffer = ByteArray(8192)
        val output = java.io.ByteArrayOutputStream()
        var transferred = 0L
        while (true) {
            val count = input.read(buffer)
            if (count < 0) break
            if (count == 0) continue
            transferred += count
            if (transferred > maxBytes) {
                throw IOException("Patch file is larger than the $maxBytes byte limit")
            }
            output.write(buffer, 0, count)
            onProgress?.invoke(transferred, expectedLength)
        }
        if (expectedLength >= 0 && transferred != expectedLength) {
            throw IOException(
                "Download truncated: expected $expectedLength bytes but received $transferred from the patch server"
            )
        }
        if (requireNonEmpty && transferred == 0L) {
            throw IOException("Patch server returned an empty file")
        }
        return output.toByteArray()
    }

    private fun readText(path: String): String =
        read(path, MAX_METADATA_BYTES).toString(Charsets.UTF_8)

    companion object {
        /** Touhou Patch Center's content server. */
        const val DEFAULT_BASE_URL = "https://srv.thpatch.net"
        const val OVERLAY_DIR_NAME = "thpatch"
        const val INSTALLED_MARKER = ".installed"
        /** Staging folder downloads land in before the atomic commit. */
        const val STAGING_DIR_NAME = ".lang-staging"
        /** Previous overlay parked here while a commit swaps trees. */
        const val OVERLAY_BACKUP_NAME = ".thpatch-old"
        /** Default language code: English. */
        const val DEFAULT_LANGUAGE = "lang_en"

        /** `patch.js` and `files.js` are listings; `files.js` grows with the
         *  catalogue, so the cap leaves generous room while staying bounded. */
        const val MAX_METADATA_BYTES = 4L * 1024L * 1024L

        /**
         * One downloaded patch file. The largest legitimate file is a TH06 archive
         * replacement of a few MiB, so this cap leaves ample room while still
         * failing a stream that never ends.
         */
        const val MAX_ASSET_BYTES = 64L * 1024L * 1024L

        /**
         * Download attempts per file before an install gives up. Retries
         * cover recoverable failures only (see isRetryable); a file that
         * never verifies fails the whole install rather than being
         * written unverified.
         */
        const val MAX_DOWNLOAD_ATTEMPTS = 3

        /**
         * Language codes Touhou Patch Center actually publishes, verified
         * against `srv.thpatch.net/<code>/patch.js` (2026-12-19 audit):
         * en, es, fr, de, it, pt, nl, pl, ru, uk, zh, ja, ko, vi, id, hu.
         * `lang_br`, `lang_mx` and `lang_zt` return 404 there, so they are
         * NOT offered up front — they live in [EXTRA_CANDIDATE_CODES], and
         * discovery still surfaces them if the server ever publishes them.
         * English is always included as fallback.
         */
        val KNOWN_LANGUAGE_CODES = listOf(
            "lang_en", "lang_es", "lang_fr", "lang_de", "lang_it",
            "lang_pt", "lang_nl", "lang_pl", "lang_ru", "lang_uk",
            "lang_zh", "lang_ja", "lang_ko", "lang_vi", "lang_id", "lang_hu"
        )

        /**
         * Further codes worth probing for a manifest. Probing costs one small
         * GET each; a 404 simply means Touhou Patch Center does not publish
         * that language, and nothing here is offered unless the server
         * actually answers with a readable patch.js.
         */
        val EXTRA_CANDIDATE_CODES = listOf(
            "lang_th", "lang_ms", "lang_fil", "lang_ar", "lang_hi",
            "lang_bn", "lang_ta", "lang_sv", "lang_da", "lang_fi",
            "lang_cs", "lang_no", "lang_tr", "lang_zt", "lang_br", "lang_mx", "lang_hm"
        )

        /**
         * Patch locations for [language] on Touhou Patch Center.
         * 1. `"" to <language>` -> `https://srv.thpatch.net/<language>/` (live thpatch.net layout)
         * 2. `"thpatch" to <language>` -> repository-prefixed mirrors/tests
         * 3. `"nmlgc" to "base_tsa"` -> shared base assets when mirrored on the same host
         */
        private fun catalogueFor(language: String): List<Pair<String, String>> = listOf(
            "" to language,
            "thpatch" to language,
            // Flat on the live server: /base_tsa/, not /nmlgc/base_tsa/ (the
            // `nmlgc/` prefix in dependency declarations is a thcrap repo
            // namespace, not a server path — see resolveDependency).
            "" to "base_tsa"
        )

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

        /**
         * Opens [url] for reading, following redirects and failing on HTTP errors
         * instead of storing an error page as if it were an archive.
         */
        private fun openUrl(url: String): Fetched {
            if (!url.startsWith("https://", ignoreCase = true)) {
                throw IOException("Refusing non-HTTPS translation URL: $url")
            }
            val connection = (URL(url).openConnection() as HttpURLConnection).apply {
                connectTimeout = 15_000
                readTimeout = 30_000
                instanceFollowRedirects = true
                setRequestProperty("User-Agent", "TH-Android-Launcher")
            }
            val code = try {
                connection.responseCode
            } catch (e: IOException) {
                connection.disconnect()
                throw e
            }
            if (code !in 200..299) {
                connection.disconnect()
                throw IOException("HTTP $code for $url")
            }
            val delegate = try {
                connection.inputStream
            } catch (e: IOException) {
                connection.disconnect()
                throw e
            }
            val stream = object : InputStream() {
                override fun read(): Int = delegate.read()
                override fun read(b: ByteArray, off: Int, len: Int): Int = delegate.read(b, off, len)
                override fun close() {
                    try {
                        delegate.close()
                    } finally {
                        connection.disconnect()
                    }
                }
            }
            return Fetched(stream, connection.contentLengthLong)
        }

        /**
         * HEAD [url] and return the HTTP status. Throws [IOException] on any
         * transport failure so discovery can tell "missing" from "offline".
         */
        private fun headStatusCode(url: String): Int {
            val connection = (URL(url).openConnection() as HttpURLConnection).apply {
                connectTimeout = 8_000
                readTimeout = 8_000
                instanceFollowRedirects = true
                setRequestProperty("User-Agent", "TH-Android-Launcher")
                requestMethod = "HEAD"
            }
            try {
                return connection.responseCode
            } finally {
                connection.disconnect()
            }
        }
    }
}
