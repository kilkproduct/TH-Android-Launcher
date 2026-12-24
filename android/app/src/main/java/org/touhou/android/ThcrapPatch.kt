package org.touhou.android

import org.json.JSONException
import org.json.JSONObject
import java.util.Locale

/**
 * One thcrap-style translation patch from Touhou Patch Center (`https://srv.thpatch.net`).
 *
 * Touhou Patch Center publishes patches as a `patch.js` manifest alongside a
 * server-generated `files.js` index listing each translated asset (e.g.
 * `th06/title02.png`, `th06/musiccmt.js`, `th07/th07logo.jpg`, `th08/spells.js`).
 * Custom repositories may also ship replacement TH06 `.dat` archives (`紅魔郷TL.dat`
 * or `KOUMAKYO_TL.dat`).
 */
internal data class ThcrapPatch(
    /** Patch id, e.g. `lang_en`. */
    val id: String,
    /** Repository the patch came from, e.g. `""` (server root) or `thpatch`. */
    val repository: String,
    /** Human description from the manifest, shown before installing. */
    val title: String,
    /** Game ids the patch declares support for, lower case (`th06`, `th07`, `th08`). */
    val games: Set<String>,
    /** Other patches this one needs first. */
    val dependencies: List<String>,
    /**
     * Paths the patch ships, from whichever of the manifest or the folder's
     * generated `files.js` listing named them, or `null` when neither did.
     */
    val files: List<String>?
) {

    /** Whether this patch says it supports [gameId]. */
    fun supports(gameId: String): Boolean = games.isEmpty() || games.any { it.equals(gameId, ignoreCase = true) }

    /** The same patch with [names] declared, for use when the manifest was silent. */
    fun withFiles(names: List<String>): ThcrapPatch = copy(files = names)

    companion object {
        /**
         * Parses the server-generated `files.js` listing for a patch folder.
         *
         * Entries map relative paths to a CRC32 integer or `[size, crc32]` pair.
         * Directories (`""`) and deleted entries (`null` / `JSONObject.NULL`) are
         * skipped cleanly.
         */
        fun parseFileList(text: String): List<String>? {
            val json = try {
                JSONObject(text)
            } catch (malformed: JSONException) {
                return null
            }
            if (json.length() == 0 && text.isNotBlank() && !text.trim().startsWith("{")) return null
            val names = mutableListOf<String>()
            for (key in json.keys()) {
                if (key.isBlank()) continue
                val value = json.opt(key)
                val isSkipped = value == null ||
                    value === JSONObject.NULL ||
                    (value is String && value.isEmpty())
                if (!isSkipped) names += key
            }
            return names
        }

        /**
         * Parses a `patch.js` manifest.
         *
         * Anything that is not a JSON object is rejected rather than guessed at.
         */
        fun parse(repositoryId: String, fallbackId: String, text: String): ThcrapPatch? {
            val json = try {
                JSONObject(text)
            } catch (malformed: JSONException) {
                return null
            }
            if (json.length() == 0 && text.isNotBlank() && !text.trim().startsWith("{")) return null
            val id = json.opt("id")?.toString()?.takeIf { it.isNotBlank() } ?: fallbackId
            val title = json.opt("title")?.toString()?.takeIf { it.isNotBlank() } ?: id
            val games = mutableSetOf<String>()
            json.optJSONArray("games")?.let { array ->
                for (i in 0 until array.length()) {
                    array.opt(i)?.toString()?.takeIf { it.isNotBlank() }?.let { games += it.lowercase() }
                }
            }
            val dependencies = mutableListOf<String>()
            json.optJSONArray("dependencies")?.let { array ->
                for (i in 0 until array.length()) {
                    array.opt(i)?.toString()?.takeIf { it.isNotBlank() }?.let { dependencies += it }
                }
            }
            val files = json.optJSONArray("files")?.let { array ->
                val listed = mutableListOf<String>()
                for (i in 0 until array.length()) {
                    array.opt(i)?.toString()?.takeIf { it.isNotBlank() }?.let { listed += it }
                }
                listed
            }
            return ThcrapPatch(
                id = id,
                repository = repositoryId,
                title = title,
                games = games,
                dependencies = dependencies,
                files = files
            )
        }
    }
}

/**
 * Which patch files belong to which game, and where they go.
 *
 * Supports all three titles (`th06`, `th07`, `th08`):
 * - TH06 supports both `.dat` archive replacements and `th06/...` loose overlay files
 *   read from `<filesDir>/games/th06/thpatch/` by `th06_android_storage.cpp`.
 * - TH07 supports `th07/...` loose overlay files read from `<filesDir>/games/th07/thpatch/`
 *   by `th07_android_filesystem.cpp`.
 * - TH08 installs full presentation packs from `srv.thpatch.net` via `libth08.so`'s
 *   built-in `th08-thcrap` engine (`Th08PatchNative`).
 */
internal object PatchInstallPlan {

    private val supportedGames = setOf("th06", "th07", "th08", "th09", "th10", "th11", "th12", "th13", "th14", "th15", "th16", "th17", "th19", "th20")
    private val th06Roles = listOf("CM", "ED", "IN", "MD", "ST", "TL")
    private val overlayExtensions = setOf(
        ".png",
        ".jpg",
        ".jpeg",
        ".bmp",
        ".jdiff",
        ".js",
        ".txt",
        ".anm",
        ".msg",
        ".end",
        ".ecl"
    )

    /**
     * How (or whether) this launcher can use one loose overlay file.
     *
     * The classic thcrap file set mixes three kinds of entry. Verbatim
     * replacements (images, text, message files) load through the engines'
     * `thpatch/` probes. `.jdiff` dialogue diffs and `.js` scripts are data
     * for thcrap's hook engine — per-game patches that rewrite message
     * files on the fly — which none of the launcher's engines implement, so
     * installing them verbatim changes nothing on screen. They are
     * classified UNSUPPORTED and skipped (counted for the install report)
     * rather than written as dead files. `musiccmt.js` is the one script
     * with a launcher-side consumer: the installer converts it to the
     * `musiccmt.txt` TH06/TH07 read.
     */
    enum class OverlayKind {
        VERBATIM,
        UNSUPPORTED,
    }

    /** Whether [rel] (an [overlayRelativePath] result) installs verbatim. */
    fun overlayKindOf(rel: String): OverlayKind {
        val lower = rel.lowercase(Locale.ROOT)
        return when {
            lower.endsWith(".jdiff") -> OverlayKind.UNSUPPORTED
            lower.endsWith(".js") && !rel.equals("musiccmt.js", ignoreCase = true) ->
                OverlayKind.UNSUPPORTED
            else -> OverlayKind.VERBATIM
        }
    }

    fun roleOfArchive(name: String): String? {
        val base = name.substringAfterLast('/')
        th06Roles.firstOrNull { base.endsWith("${it}.dat") }?.let { return it }
        th06Roles.firstOrNull { base.endsWith("${it}.dat", ignoreCase = true) }?.let { return it }
        return null
    }

    /** Whether an English translation patch from thpatch is supported for [gameId]. */
    fun supportedFor(gameId: String): Boolean = gameId.lowercase(Locale.ROOT) in supportedGames

    /**
     * Maps a loose thpatch path (e.g. `th06/title02.png`, `th07/musiccmt.js`, or
     * `stringdefs.js`) to a safe relative destination inside `<games>/<gameId>/thpatch/`,
     * or returns `null` when [patchFilePath] does not belong to [gameId]'s overlay.
     */
    fun overlayRelativePath(gameId: String, patchFilePath: String): String? {
        val id = gameId.lowercase(Locale.ROOT)
        if (!supportedFor(id)) return null
        val normalized = normalizeSafeRelative(patchFilePath) ?: return null
        if (normalized == "stringdefs.js") return normalized
        val prefix = "$id/"
        if (!normalized.startsWith(prefix)) return null
        val inner = normalized.removePrefix(prefix)
        if (inner.isEmpty()) return null
        val lower = inner.lowercase(Locale.ROOT)
        return inner.takeIf { overlayExtensions.any { ext -> lower.endsWith(ext) } }
    }

    /**
     * Patch file paths that should be installed for [gameId].
     *
     * Matches TH06 archive `.dat` roles as well as per-game loose overlay files under
     * `<gameId>/...` that an engine can load verbatim. `.jdiff` diffs and thcrap
     * scripts are excluded (see [unsupportedFiles]); `musiccmt.js` stays because
     * the installer converts it to `musiccmt.txt`.
     */
    fun installableFiles(gameId: String, patch: ThcrapPatch): List<String> {
        val id = gameId.lowercase(Locale.ROOT)
        if (!supportedFor(id)) return emptyList()
        val files = patch.files ?: return emptyList()
        return files.filter { path ->
            (id == "th06" && roleOfArchive(path) != null) ||
                (overlayRelativePath(id, path)?.let { overlayKindOf(it) } == OverlayKind.VERBATIM)
        }
    }

    /**
     * Overlay entries this launcher cannot apply for [gameId] (`.jdiff` diffs
     * and thcrap scripts). Installation skips them; the count is surfaced so
     * the user is never told a partial patch was complete.
     */
    fun unsupportedFiles(gameId: String, patch: ThcrapPatch): List<String> {
        val id = gameId.lowercase(Locale.ROOT)
        if (!supportedFor(id)) return emptyList()
        val files = patch.files ?: return emptyList()
        return files.filter { path ->
            overlayRelativePath(id, path)?.let { overlayKindOf(it) } == OverlayKind.UNSUPPORTED
        }
    }

    /**
     * The on-disk archive name a TH06 `.dat` patch file must take so the engine
     * picks it up instead of leaving two candidates for one role.
     */
    fun installedNameFor(gameId: String, patchFilePath: String, existingNames: List<String>): String? {
        if (!gameId.equals("th06", ignoreCase = true)) return null
        val base = patchFilePath.substringAfterLast('/')
        val role = roleOfArchive(base) ?: return null
        existingNames.firstOrNull { roleOfArchive(it) == role }?.let { return it }
        return base
    }

    private fun normalizeSafeRelative(raw: String): String? {
        if (raw.isEmpty() || raw.contains('\\') || raw.startsWith('/')) return null
        val segments = raw.split('/')
        if (segments.any { it.isEmpty() || it == "." || it == ".." || it.any { ch -> ch.code < 0x20 } }) {
            return null
        }
        return segments.joinToString("/")
    }
}
