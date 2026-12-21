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
 * - For TH06 & TH07, loose patch files are installed atomically under
 *   `<games>/<gameId>/thpatch/`. `musiccmt.js` is converted to `thpatch/musiccmt.txt`.
 * - For TH08, [MainActivity] invokes `Th08PatchNative.installEnglish` so
 *   `libth08.so`'s built-in `th08-thcrap` engine builds the complete native pack.
 */
internal class TranslationInstaller(
    /** Root of the private game installs, i.e. `filesDir/games`. */
    private val root: File,
    /** Language code for the patch, e.g. "lang_en", "lang_es". Defaults to English. */
    private val language: String = DEFAULT_LANGUAGE,
    /** Where patch content is fetched from. Overridden in tests. */
    private val baseUrl: String = DEFAULT_BASE_URL,
    private val open: (String) -> InputStream = ::openUrl,
    /** Main-thread handler for progress callbacks. Defaults to the UI looper. */
    private val mainHandler: Handler = Handler(Looper.getMainLooper()),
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
    fun discoverAvailableLanguages(callback: (List<String>) -> Unit) {
        backgroundExecutor.submit {
            val found = mutableListOf<String>()
            for (code in KNOWN_LANGUAGE_CODES) {
                val probeUrl = "$baseUrl/$code/patch.js"
                try {
                    val conn = (URL(probeUrl).openConnection() as HttpURLConnection).apply {
                        connectTimeout = 8_000
                        readTimeout = 8_000
                        instanceFollowRedirects = true
                        setRequestProperty("User-Agent", "TH-Android-Launcher")
                        requestMethod = "HEAD"
                    }
                    val code_ = conn.responseCode
                    conn.disconnect()
                    if (code_ in 200..299) {
                        found += code
                    }
                } catch (_: Exception) {
                    // Probe failed — this language is not published. Move on.
                }
            }
            // Always include English as a fallback even if the probe missed it.
            if (!found.contains(DEFAULT_LANGUAGE)) found.add(0, DEFAULT_LANGUAGE)
            found.sort()
            mainHandler.post { callback(found) }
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
        for ((repository, patchId) in catalogueFor(language)) {
            if (patchId in seenPatchIds) continue
            val patch = runCatching { patch(repository, patchId) }.getOrNull() ?: continue
            if (!patch.supports(gameId)) continue
            seenPatchIds += patch.id
            offers += Offer(repository, patch.id, patch.title, supported = true)
        }
        return offers
    }

    /** Reads one patch manifest and, when the manifest omits `files`, resolves `files.js`. */
    fun patch(repository: String, patchId: String): ThcrapPatch {
        val prefix = remotePrefix(repository, patchId)
        val manifest = ThcrapPatch.parse(repository, patchId, readText("${prefix}patch.js"))
            ?: throw IOException("${prefix.trimEnd('/')} has no readable patch.js")
        return manifest.files?.let { manifest } ?: patchFiles(prefix)?.let { manifest.withFiles(it) } ?: manifest
    }

    private fun patchFiles(prefix: String): List<String>? {
        val text = try {
            readText("${prefix}files.js")
        } catch (missing: IOException) {
            return null
        }
        return ThcrapPatch.parseFileList(text)
    }

    /**
     * Downloads [patch] and writes its files atomically into `<root>/<gameId>`.
     *
     * Progress is reported per file with byte counts when the server provides
     * Content-Length. TH06 `.dat` archive replacements are written at the game
     * directory root; loose `thpatch` files are written under
     * `<root>/<gameId>/thpatch/`. Returns the installed file names.
     */
    fun install(gameId: String, patch: ThcrapPatch, progress: Progress = Progress { _, _, _ -> }): List<String> {
        val gameDir = File(root, gameId)
        if (!gameDir.isDirectory) throw IOException("Import $gameId before installing a translation")
        val existing = gameDir.listFiles()?.map { it.name } ?: emptyList()
        val installable = PatchInstallPlan.installableFiles(gameId, patch)
        if (installable.isEmpty()) {
            throw IOException(
                if (!PatchInstallPlan.supportedFor(gameId)) {
                    "$gameId cannot be translated by replacing data files"
                } else {
                    "${patch.title} ships no files this game can load"
                }
            )
        }

        val installed = mutableListOf<String>()
        val overlayRoot = File(gameDir, OVERLAY_DIR_NAME)
        val total = installable.size
        var overlayInstalled = false

        installable.forEachIndexed { index, path ->
            val archiveName = PatchInstallPlan.installedNameFor(gameId, path, existing)
            if (archiveName != null) {
                progress.report("Downloading $archiveName (${index + 1}/$total)", -1L, -1L)
                val bytes = read("${patch.pathPrefix}$path") { transferred, total ->
                    progress.report("Downloading $archiveName (${index + 1}/$total)", transferred, total)
                }
                writeAtomically(gameDir, File(gameDir, archiveName), bytes)
                installed += archiveName
            } else {
                val rel = PatchInstallPlan.overlayRelativePath(gameId, path) ?: return@forEachIndexed
                val shortName = rel.substringAfterLast('/')
                progress.report("Downloading $shortName (${index + 1}/$total)", -1L, -1L)
                val bytes = read("${patch.pathPrefix}$path") { transferred, total ->
                    progress.report("Downloading $shortName (${index + 1}/$total)", transferred, total)
                }
                val target = File(overlayRoot, rel)
                val parent = target.parentFile ?: overlayRoot
                if (!parent.isDirectory && !parent.mkdirs()) {
                    throw IOException("Could not create patch folder ${parent.name}")
                }
                writeAtomically(parent, target, bytes)
                installed += rel
                overlayInstalled = true

                if (rel.equals("musiccmt.js", ignoreCase = true)) {
                    convertMusicCmtJsonToTxt(bytes.toString(Charsets.UTF_8))?.let { txt ->
                        writeAtomically(overlayRoot, File(overlayRoot, "musiccmt.txt"), txt.toByteArray(Charsets.UTF_8))
                    }
                }
            }
        }

        if (overlayInstalled || installed.isNotEmpty()) {
            if (!overlayRoot.isDirectory) overlayRoot.mkdirs()
            val markerContent = "patch=${patch.id}\nfiles=${installed.size}\n".toByteArray(Charsets.UTF_8)
            writeAtomically(overlayRoot, File(overlayRoot, INSTALLED_MARKER), markerContent)
        }
        return installed
    }

    private fun writeAtomically(parentDir: File, target: File, bytes: ByteArray) {
        val temp = File(parentDir, ".incoming-${target.name}")
        try {
            temp.writeBytes(bytes)
            if (target.exists() && !target.delete()) {
                throw IOException("Could not replace ${target.name}")
            }
            if (!temp.renameTo(target)) {
                throw IOException("Could not replace ${target.name}")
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

    /**
     * Reads [path], refusing anything longer than [maxBytes].
     *
     * The body is buffered because a patch file is written in one atomic step, so
     * the cap has to be enforced while reading rather than from a header the
     * server chooses. Without it a runaway or hostile stream would be buffered
     * until the process ran out of memory.
     */
    private fun read(
        path: String,
        maxBytes: Long = MAX_ASSET_BYTES,
        onProgress: ((transferred: Long, total: Long) -> Unit)? = null
    ): ByteArray = open("$baseUrl/$path").use { input ->
        readBounded(input, maxBytes, onProgress)
    }

    /** Reads [input] in 8 KiB chunks, reporting progress, up to [maxBytes]. */
    internal fun readBounded(
        input: InputStream,
        maxBytes: Long,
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
            // Content-Length is not visible through the open lambda, so only the
            // number of bytes transferred so far is reported; -1 means "unknown".
            onProgress?.invoke(transferred, -1L)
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
        /** Default language code: English. */
        const val DEFAULT_LANGUAGE = "lang_en"

        /** `patch.js` and `files.js` are small listings; 1 MiB is generous for them. */
        const val MAX_METADATA_BYTES = 1024L * 1024L

        /**
         * One downloaded patch file. The largest legitimate file is a TH06 archive
         * replacement of a few MiB, so this cap leaves ample room while still
         * failing a stream that never ends.
         */
        const val MAX_ASSET_BYTES = 64L * 1024L * 1024L

        /**
         * Known thcrap language codes, probed at runtime to discover which the
         * patch center actually publishes. English is always included as fallback.
         */
        val KNOWN_LANGUAGE_CODES = listOf(
            "lang_en", "lang_es", "lang_fr", "lang_de", "lang_it",
            "lang_zh", "lang_zt", "lang_ru", "lang_ko", "lang_pl",
            "lang_pt", "lang_nl", "lang_ja", "lang_uk", "lang_vi"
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
            "lang_cs", "lang_no", "lang_tr", "lang_id"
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
            "nmlgc" to "base_tsa"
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
        private fun openUrl(url: String): InputStream {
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
            return object : InputStream() {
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
        }
    }
}
