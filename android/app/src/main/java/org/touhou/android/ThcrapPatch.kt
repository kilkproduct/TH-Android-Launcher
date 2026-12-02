package org.touhou.android

import org.json.JSONException
import org.json.JSONObject

/**
 * One installed thcrap-style translation patch, as it appears on disk.
 *
 * Touhou Patch Center publishes translations as a *patch*: a `patch.js` manifest
 * plus files named after the paths the game itself opens (for TH06,
 * `紅魔郷TL.dat` or `KOUMAKYO_TL.dat`). Installing a translation therefore means
 * fetching those files and shadowing the game's own copies, which is why this
 * parses rather than copies: the manifest decides what to fetch.
 */
internal data class ThcrapPatch(
    /** Patch id, e.g. `lang_en`. */
    val id: String,
    /** Repository the patch came from, e.g. `thpatch`. */
    val repository: String,
    /** Human description from the manifest, shown before installing. */
    val title: String,
    /** Game ids the patch declares support for, lower case (`th06`, `th07`). */
    val games: Set<String>,
    /** Other patches this one needs first. */
    val dependencies: List<String>,
    /**
     * Paths the patch ships, from whichever of the manifest or the folder's
     * generated listing named them, or `null` when neither did. An empty list is
     * a manifest that explicitly declares it ships nothing.
     *
     * thcrap patches do not have to list files: the server generates a `files.js`
     * listing for every published folder, which is what the client actually uses.
     * Only when both are silent is the patch treated as uninterpretable here.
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
         * The listing is a JSON object mapping file names to `[size, crc32]`
         * pairs, e.g. `{"紅魔郷TL.dat": [1234, 5678]}`. Only the names matter here;
         * the sizes and checksums describe files this app is not going to verify
         * byte-for-byte against an archive it deliberately replaces. A file with
         * an empty value is a directory and is skipped.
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
                val isDirectory = value == null || (value is String && value.isEmpty())
                if (!isDirectory) names += key
            }
            return names
        }

        /**
         * Parses a `patch.js` manifest.
         *
         * thcrap manifests are JSON objects with varying shapes; only the fields
         * this app can honour are read, and an unsupported but well-formed
         * manifest is still accepted so a patch that merely lists files works.
         * Anything that is not JSON is rejected, because guessing at a broken
         * manifest would install files the patch author never meant to ship.
         */
        fun parse(repositoryId: String, fallbackId: String, text: String): ThcrapPatch? {
            // JSONException is what a real org.json throws for malformed input. The
            // Android SDK's unit-test stub returns defaults instead, so a manifest
            // that is not an object is also rejected by checking the result.
            val json = try {
                JSONObject(text)
            } catch (malformed: JSONException) {
                return null
            }
            if (json.length() == 0 && text.isNotBlank() && !text.trim().startsWith("{")) return null
            // optString() returns "" on Android but null from the SDK's stub, so
            // every read is treated as possibly absent rather than assumed empty.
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
            // An explicit list, or null meaning "everything in the folder". The
            // distinction matters: an empty list would install nothing silently.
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
 * The patch directory is mirrored onto the game directory: a file the patch
 * calls `紅魔郷TL.dat` is the TL archive. That is also how the engine's own name
 * resolution already works, so an installed patch needs no engine change.
 */
internal object PatchInstallPlan {

    /**
     * Archive roles a translation replaces. TH06's dialogue lives in the TL
     * archive and its endings in ED; TH07 keeps both in th07.dat, so nothing is
     * shadowed there and the patch is reported as unsupported rather than
     * silently doing nothing.
     */
    private val th06Roles = listOf("CM", "ED", "IN", "MD", "ST", "TL")

    /**
     * The role a name names, matched against `<role>.dat` rather than the
     * engine's looser suffix table.
     *
     * `Th06ImportRules.roleOf` asks whether a name ends with a role suffix, which
     * makes `紅魔郷ED.DAT` match `DAT` before it matches `ED.DAT`. For deciding
     * what a *patch file* is, the role has to win: the part before `.dat` is the
     * whole answer. Case is honoured first, then ignored, so both spellings
     * Touhou installs use are recognised.
     */
    fun roleOfArchive(name: String): String? {
        val base = name.substringAfterLast('/')
        th06Roles.firstOrNull { base.endsWith("${it}.dat") }?.let { return it }
        th06Roles.firstOrNull { base.endsWith("${it}.dat", ignoreCase = true) }?.let { return it }
        return null
    }

    /** Whether a translation patch can actually change what this title displays. */
    fun supportedFor(gameId: String): Boolean = gameId == "th06"

    /**
     * Patch file paths that should be installed over the game's own files.
     *
     * Only files the engine will open are mapped: archive names.
     * Patch metadata (`patch.js`, `repo.js`, images the patch keeps for its own
     * bookkeeping) is not copied, because writing it into the game directory
     * would leave files the engine never reads.
     */
    fun installableFiles(gameId: String, patch: ThcrapPatch): List<String> {
        val files = patch.files ?: return emptyList()
        return when (gameId) {
            "th06" -> files.filter { roleOfArchive(it) != null }
            else -> emptyList()
        }
    }

    /**
     * The name a patch file must take on disk so the engine picks it up.
     *
     * The patch and the retail install do not agree on spelling — a patch may
     * ship `KOUMAKYO_TL.dat` for an install whose file is `紅魔郷TL.dat`. The
     * installed copy therefore takes the *existing* file's name, so the engine
     * opens the patched data instead of finding two candidates for one role.
     */
    fun installedNameFor(gameId: String, patchFilePath: String, existingNames: List<String>): String? {
        val base = patchFilePath.substringAfterLast('/')
        val role = roleOfArchive(base) ?: return null
        existingNames.firstOrNull { roleOfArchive(it) == role }?.let { return it }
        // Nothing of that role installed yet: keep the patch's own spelling.
        return base
    }
}
