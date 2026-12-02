package org.touhou.android

import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL

/**
 * Fetches a translation patch from Touhou Patch Center and installs its archives
 * over the game's own, so the engine loads translated data with no runtime hooks.
 *
 * thcrap normally runs as a Windows DLL that patches a live process. Nothing
 * here does that: a patch ships replacement game data, and this copies the parts
 * the engine opens. That is the only mechanism available on this port, and it
 * keeps the engine untouched.
 *
 * The server layout is the one Touhou Patch Center documents: a repository
 * directory per patch, a `patch.js` manifest inside it, and each manifest file
 * alongside. Files are fetched over HTTPS only.
 */
internal class TranslationInstaller(
    /** Root of the private game installs, i.e. `filesDir/games`. */
    private val root: File,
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
     * The offer list is static because the server has no index endpoint that
     * returns a machine-readable catalogue; these are the host and repository
     * names Touhou Patch Center publishes. A patch whose manifest cannot be read
     * is omitted rather than offered and then failing at install time.
     */
    fun offersFor(gameId: String): List<Offer> {
        if (!PatchInstallPlan.supportedFor(gameId)) return emptyList()
        val offers = mutableListOf<Offer>()
        for ((repository, patchId) in CATALOGUE) {
            val patch = runCatching { patch(repository, patchId) }.getOrNull() ?: continue
            if (!patch.supports(gameId)) continue
            offers += Offer(repository, patch.id, patch.title, supported = true)
        }
        return offers
    }

    /**
     * Reads one patch, resolving what it ships.
     *
     * The manifest usually does not list the files; the server's generated
     * `files.js` does, and that is what a thcrap client reads too. Only when the
     * manifest names files itself is the listing skipped, since the manifest is
     * the author's statement about the patch while the listing is an inventory of
     * a folder that may also hold build by-products.
     */
    fun patch(repository: String, patchId: String): ThcrapPatch {
        val manifest = ThcrapPatch.parse(repository, patchId, readText("$repository/$patchId/patch.js"))
            ?: throw IOException("$repository/$patchId has no readable patch.js")
        return manifest.files?.let { manifest } ?: patchFiles(repository, patchId)?.let { manifest.withFiles(it) } ?: manifest
    }

    /**
     * The server's generated listing for a patch folder, or null when the server
     * does not publish one. A missing listing is not an error by itself: the
     * manifest may still have named its files.
     */
    private fun patchFiles(repository: String, patchId: String): List<String>? {
        val text = try {
            readText("$repository/$patchId/files.js")
        } catch (missing: IOException) {
            // No listing for this folder; the manifest may still have named files.
            // Anything else is a real fetch failure and must reach the player.
            return null
        }
        return ThcrapPatch.parseFileList(text)
    }

    /**
     * Downloads [patch] and writes its archive files into the game directory.
     *
     * Each file is written to a temporary name and renamed into place, so an
     * interrupted download cannot leave a half-written archive that the engine
     * would then fail to open. Returns the installed file names.
     */
    fun install(gameId: String, patch: ThcrapPatch, progress: Progress = Progress { }): List<String> {
        // The game lives at <root>/<gameId>; nothing is fetched until the game
        // itself is present, so a translation can never be installed over an
        // empty directory and then look like a broken install.
        val gameDir = File(root, gameId)
        if (!gameDir.isDirectory) throw IOException("Import $gameId before installing a translation")
        val existing = gameDir.listFiles()?.map { it.name } ?: emptyList()
        val installable = PatchInstallPlan.installableFiles(gameId, patch)
        if (installable.isEmpty()) {
            throw IOException(if (!PatchInstallPlan.supportedFor(gameId)) {
                "$gameId cannot be translated by replacing data files"
            } else {
                "${patch.title} ships no files this game can load"
            })
        }

        val installed = mutableListOf<String>()
        for (path in installable) {
            val targetName = PatchInstallPlan.installedNameFor(gameId, path, existing)
                ?: continue
            progress.report("Downloading $targetName")
            val bytes = read("${patch.pathPrefix}$path")
            val target = File(gameDir, targetName)
            val temp = File(gameDir, ".incoming-$targetName")
            temp.writeBytes(bytes)
            if (!temp.renameTo(target)) {
                temp.delete()
                throw IOException("Could not replace $targetName")
            }
            installed += targetName
        }
        return installed
    }

    /** Remote directory a patch's files live in. */
    private val ThcrapPatch.pathPrefix: String
        get() = "$repository/$id/"

    private fun read(path: String): ByteArray =
        open("$baseUrl/$path").use { it.readBytes() }

    private fun readText(path: String): String =
        open("$baseUrl/$path").use { it.readBytes().toString(Charsets.UTF_8) }

    companion object {
        /** Touhou Patch Center's content server. */
        const val DEFAULT_BASE_URL = "https://srv.thpatch.net"

        /**
         * Translated patches offered in the launcher.
         *
         * `lang_en` carries the English script for the Windows titles;
         * `nmlgc/base_tsa` ships the shared assets both depend on. Both are
         * published by Touhou Patch Center and licensed CC BY-SA 4.0.
         */
        private val CATALOGUE = listOf(
            "thpatch" to "lang_en",
            "nmlgc" to "base_tsa"
        )

        /**
         * Opens [url] for reading, following redirects and failing on HTTP errors
         * instead of storing an error page as if it were an archive.
         */
        private fun openUrl(url: String): InputStream {
            val connection = (URL(url).openConnection() as HttpURLConnection).apply {
                connectTimeout = 15_000
                readTimeout = 30_000
                instanceFollowRedirects = true
                setRequestProperty("User-Agent", "TouhouAndroidNative")
            }
            val code = connection.responseCode
            if (code !in 200..299) {
                connection.disconnect()
                throw IOException("HTTP $code for $url")
            }
            return connection.inputStream
        }
    }
}
