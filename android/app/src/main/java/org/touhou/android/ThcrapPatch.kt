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
/**
 * Integrity data Touhou Patch Center publishes for one patch file in
 * `files.js`: either a bare CRC32 integer, a `[size, crc32]` pair, or
 * neither when the server only says the file exists. [crc32] is the
 * *unsigned* 32-bit value (server numbers exceed the signed Int range),
 * as computed by `java.util.zip.CRC32` over the file bytes.
 */
internal data class FileIntegrity(
    /** Declared byte length, or null when the listing gave only a CRC32. */
    val size: Long?,
    /** Declared unsigned CRC32, or null when the listing gave none. */
    val crc32: Long?,
)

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
    val files: List<String>?,
    /**
     * Per-file integrity from `files.js`, keyed by the same relative paths
     * as [files]. Empty when the listing carried no usable values (or was
     * never fetched); the installer verifies a download against an entry
     * only when one is present, and fails the install on a mismatch.
     */
    val fileIntegrity: Map<String, FileIntegrity> = emptyMap(),
) {

    /** Whether this patch says it supports [gameId]. */
    fun supports(gameId: String): Boolean = games.isEmpty() || games.any { it.equals(gameId, ignoreCase = true) }

    /** The same patch with [names] declared, for use when the manifest was silent. */
    fun withFiles(names: List<String>): ThcrapPatch = copy(files = names)

    /** The same patch with [names] and their published integrity declared. */
    fun withFiles(names: List<String>, integrity: Map<String, FileIntegrity>): ThcrapPatch =
        copy(files = names, fileIntegrity = integrity)

    /** Integrity this patch declares for [path], or null when it declares none. */
    fun integrityOf(path: String): FileIntegrity? = fileIntegrity[path]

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
         * Parses `files.js` with the integrity values the name-only parse
         * throws away: each entry maps to a bare CRC32, a `[size, crc32]`
         * pair, or null (server-side deletion, kept out entirely).
         *
         * Returns null on malformed JSON, mirroring [parseFileList], so a
         * listing that cannot be understood fails the install instead of
         * installing unverified files under a "verified" banner.
         */
        fun parseFileListDetailed(text: String): Map<String, FileIntegrity>? {
            val json = try {
                JSONObject(text)
            } catch (malformed: JSONException) {
                return null
            }
            if (json.length() == 0 && text.isNotBlank() && !text.trim().startsWith("{")) return null
            val result = LinkedHashMap<String, FileIntegrity>()
            for (key in json.keys()) {
                if (key.isBlank()) continue
                val value = json.opt(key)
                when (value) {
                    null, JSONObject.NULL -> continue // deleted server-side
                    is Number -> result[key] = FileIntegrity(size = null, crc32 = value.toLong() and 0xFFFF_FFFFL)
                    is org.json.JSONArray -> {
                        val size = value.opt(0)
                        val crc = value.opt(1)
                        result[key] = FileIntegrity(
                            size = (size as? Number)?.toLong(),
                            crc32 = (crc as? Number)?.toLong()?.and(0xFFFF_FFFFL),
                        )
                    }
                    is String -> if (value.isNotEmpty()) result[key] = FileIntegrity(null, null)
                    else -> Unit
                }
            }
            return result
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
     * `thpatch/` probes. Dialogue `.jdiff` diffs in the families thcrap
     * hooks implement (`*.msg.jdiff`, `msg*.dat.jdiff`, `*.end.jdiff`) are
     * DIFF entries: installed into the overlay like verbatim files and
     * applied by the engine hosts at file load (`msg_jdiff.hpp`, a port of
     * thcrap-tsa's message patcher). The remaining `.jdiff` payloads
     * (`.anm`/`.ecl` header diffs) and `.js` scripts have no launcher-side
     * consumer, so they are classified UNSUPPORTED and skipped (counted
     * for the install report) rather than written as dead files.
     * `musiccmt.js` is the one script with a launcher-side consumer: the
     * installer converts it to the `musiccmt.txt` TH06/TH07 read.
     */
    enum class OverlayKind {
        VERBATIM,
        DIFF,
        UNSUPPORTED,
    }

    /**
     * Whether a lowercase overlay-relative `.jdiff` path belongs to a family
     * the engine hosts apply at load time — mirrors `msg_jdiff.hpp`'s
     * `jdiff_kind_for_basename` and the Python packager's `_appliable_jdiff`.
     */
    fun isAppliableJdiff(lowerRel: String): Boolean {
        val base = lowerRel.substringAfterLast('/')
        return base.endsWith(".msg.jdiff") ||
            base.endsWith(".end.jdiff") ||
            (base.endsWith(".dat.jdiff") && base.startsWith("msg"))
    }

    /** Whether [rel] (an [overlayRelativePath] result) installs for [gameId]. */
    fun overlayKindOf(gameId: String, rel: String): OverlayKind {
        val lower = rel.lowercase(Locale.ROOT)
        // musiccmt.js converts to the musiccmt.txt TH06/TH07 read. On later
        // titles (verified: TH20's lang_pt) it stays thcrap script data the
        // engine never consumes as a loose file, so it is unsupported there
        // — counting it loadable would call a scripts-only pack "partial".
        val convertibleMusicCmt = rel.equals("musiccmt.js", ignoreCase = true) &&
            gameId.lowercase(Locale.ROOT) in setOf("th06", "th07")
        return when {
            lower.endsWith(".jdiff") ->
                if (isAppliableJdiff(lower)) OverlayKind.DIFF else OverlayKind.UNSUPPORTED
            lower.endsWith(".js") && !convertibleMusicCmt -> OverlayKind.UNSUPPORTED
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
     * `<gameId>/...` that an engine can load verbatim or apply as a dialogue
     * diff. Non-appliable `.jdiff` diffs and thcrap scripts are excluded (see
     * [unsupportedFiles]); `musiccmt.js` stays because the installer converts
     * it to `musiccmt.txt`.
     */
    fun installableFiles(gameId: String, patch: ThcrapPatch): List<String> {
        val id = gameId.lowercase(Locale.ROOT)
        if (!supportedFor(id)) return emptyList()
        val files = patch.files ?: return emptyList()
        return files.filter { path ->
            (id == "th06" && roleOfArchive(path) != null) ||
                (overlayRelativePath(id, path)?.let { overlayKindOf(id, it) }
                    ?.let { it != OverlayKind.UNSUPPORTED } == true)
        }
    }

    /**
     * Overlay entries this launcher cannot apply for [gameId] (non-appliable
     * `.jdiff` diffs and thcrap scripts). Installation skips them; the count
     * is surfaced so the user is never told a partial patch was complete.
     */
    fun unsupportedFiles(gameId: String, patch: ThcrapPatch): List<String> {
        val id = gameId.lowercase(Locale.ROOT)
        if (!supportedFor(id)) return emptyList()
        val files = patch.files ?: return emptyList()
        return files.filter { path ->
            overlayRelativePath(id, path)?.let { overlayKindOf(id, it) } == OverlayKind.UNSUPPORTED
        }
    }

    /**
     * How much of THIS launcher's translation story one patch covers for
     * one game, from the server's own `files.js` listing (the manifests
     * publish no per-game list, so the listing's `<gameId>/` prefixes are
     * the only honest source).
     */
    enum class Coverage {
        /** Every listed entry for the game can be applied by this launcher. */
        FULL,

        /** Some entries load; the rest are `.js` scripts / unhandled diffs. */
        PARTIAL,

        /** Entries exist but none can be applied (dialogue diffs/scripts only). */
        UNSUPPORTED_ONLY,

        /** The patch lists nothing for this game (or no listing was fetched). */
        NONE,
    }

    /**
     * Coverage of [patch] for [gameId]. TH06 `.dat` archive replacements
     * count as loadable entries, as does the shared `stringdefs.js` rule
     * inside [overlayRelativePath]. A patch whose listing was never
     * fetched (`files == null`) reports [Coverage.NONE] rather than
     * guessing — the structural availability rules still apply then.
     */
    fun coverage(gameId: String, patch: ThcrapPatch): Coverage {
        val id = gameId.lowercase(Locale.ROOT)
        if (!supportedFor(id)) return Coverage.NONE
        val files = patch.files ?: return Coverage.NONE
        var loadable = 0
        var unsupported = 0
        for (path in files) {
            if (id == "th06" && roleOfArchive(path) != null) {
                loadable++
                continue
            }
            val rel = overlayRelativePath(id, path) ?: continue
            if (overlayKindOf(id, rel) != OverlayKind.UNSUPPORTED) loadable++ else unsupported++
        }
        return when {
            loadable > 0 && unsupported == 0 -> Coverage.FULL
            loadable > 0 -> Coverage.PARTIAL
            unsupported > 0 -> Coverage.UNSUPPORTED_ONLY
            else -> Coverage.NONE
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
