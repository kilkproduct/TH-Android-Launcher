package org.touhou.android

import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL

/**
 * Fetches an English translation patch from Touhou Patch Center (`https://srv.thpatch.net`)
 * over HTTPS and installs it into the game's private storage directory.
 *
 * - Real Touhou Patch Center serves `lang_en` directly at `https://srv.thpatch.net/lang_en/`
 *   with `patch.js`, `files.js`, and per-game folders (`th06/`, `th07/`, `th08/`).
 * - For TH06 & TH07, loose patch files (textures, dialogue/ending diffs, spell names,
 *   and Music Room comments) are installed atomically under `<games>/<gameId>/thpatch/`,
 *   which `th06_android_storage.cpp` and `th07_android_filesystem.cpp` read ahead of the
 *   user's unmodified archives. `musiccmt.js` is also converted to `thpatch/musiccmt.txt`.
 * - Custom repositories shipping TH06 `.dat` archive replacements remain supported and
 *   replace the matching archive atomically.
 * - For TH08, [MainActivity] invokes [Th08PatchNative.installEnglish] so `libth08.so`'s
 *   built-in `th08-thcrap` engine builds the complete native presentation pack.
 */
internal class TranslationInstaller(
    /** Root of the private game installs, i.e. `filesDir/games`. */
    private val root: File,
    /** Language code for the patch, e.g. "lang_en", "lang_es". Defaults to English. */
    private val language: String = DEFAULT_LANGUAGE,
    /** Where patch content is fetched from. Overridden in tests. */
    private val baseUrl: String = DEFAULT_BASE_URL,
    private val open: (String) -> InputStream = ::openUrl
) {

    /** Listing entry a patch is offered by. */
    data class Offer(
        val repository: String,
        val patchId: String,
        val title: String,
        val supported: Boolean
    )

    /** Progress reports go to the UI thread via the caller. */
    fun interface Progress {
        fun report(message: String)
    }

    /**
     * Patches published for one game.
     *
     * Checks Touhou Patch Center's live root layout (`lang_en`) first, then legacy
     * repository-prefixed paths (`thpatch/lang_en`, `nmlgc/base_tsa`).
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
     * TH06 `.dat` archive replacements are written at the game directory root; loose
     * `thpatch` files are written under `<root>/<gameId>/thpatch/`. Returns the
     * installed file names.
     */
    fun install(gameId: String, patch: ThcrapPatch, progress: Progress = Progress { }): List<String> {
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
                progress.report("Downloading $archiveName (${index + 1}/$total)")
                val bytes = read("${patch.pathPrefix}$path")
                writeAtomically(gameDir, File(gameDir, archiveName), bytes)
                installed += archiveName
            } else {
                val rel = PatchInstallPlan.overlayRelativePath(gameId, path) ?: return@forEachIndexed
                val shortName = rel.substringAfterLast('/')
                progress.report("Downloading $shortName (${index + 1}/$total)")
                val bytes = read("${patch.pathPrefix}$path")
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

    private fun read(path: String): ByteArray =
        open("$baseUrl/$path").use { it.readBytes() }

    private fun readText(path: String): String =
        open("$baseUrl/$path").use { it.readBytes().toString(Charsets.UTF_8) }

    companion object {
        /** Touhou Patch Center's content server. */
        const val DEFAULT_BASE_URL = "https://srv.thpatch.net"
        const val OVERLAY_DIR_NAME = "thpatch"
        const val INSTALLED_MARKER = ".installed"
        /** Default language code: English. */
        const val DEFAULT_LANGUAGE = "lang_en"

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
