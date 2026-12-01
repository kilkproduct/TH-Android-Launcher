package org.touhou.android

import java.io.IOException

/**
 * Pure policy helpers kept separate so Android unit tests can exercise import rules.
 *
 * TH06 ships its six archives under several spellings: the Japanese release uses
 * `紅魔郷CM.dat`, the English release uses `KOUMAKYO_CM.dat`, and patched or
 * rebuilt installs commonly use prefixed/mixed-case names such as
 * `th06e_CM.DAT`. The reference engine itself does not rely on one exact
 * spelling: it resolves each archive by suffix (`*CM.dat`, `*ED.DAT`, …).
 *
 * Requiring an exact canonical name rejected real, legitimate installs, so
 * resolution is suffix-based and case-insensitive instead. A role that matches
 * two different files is ambiguous and is rejected rather than guessed.
 */
internal object Th06ImportRules {
    /**
     * Suffixes for the background-music archive. It is a single file, not one of
     * the six role archives, and the engine opens it directly rather than through
     * PBG3 (it holds BGM positions and the track data WAVs are read from it).
     */
    private val musicSuffixes = listOf("thbgm.dat")

    /** True when a file name is the BGM archive under any common spelling. */
    fun isMusicArchive(name: String): Boolean =
        musicSuffixes.any { suffix -> name.endsWith(suffix, ignoreCase = true) }

    /**
     * Role suffixes in engine order (CM, ED, IN, MD, ST, TL). `ED` is listed
     * with the source's `.DAT` spelling first, then the common `.dat` form,
     * because the reference engine's own suffix table does the same.
     */
    private val roleSuffixes = listOf(
        listOf("CM.dat"),
        listOf("ED.DAT", "ED.dat"),
        listOf("IN.dat"),
        listOf("MD.dat"),
        listOf("ST.dat"),
        listOf("TL.dat")
    )

    /** Human-readable role names used in error messages. */
    private val roleNames = listOf("CM", "ED", "IN", "MD", "ST", "TL")

    /**
     * Translation-patch archives the engine treats as fallbacks. When both a
     * normal archive and one of these fill the same role, the engine loads the
     * normal one (`th06c_CM.DAT` wins over `TOLOL_CM.DAT`), so mirrors of a
     * patched install must not be reported as an ambiguous set.
     */
    private fun isFallbackArchive(name: String): Boolean {
        val base = name.substringAfterLast('/').substringAfterLast('\\')
        return base.startsWith("TOLOL", ignoreCase = true) || base.startsWith("TOTOL", ignoreCase = true)
    }

    /**
     * Files in the folder that belong to one role, matched by suffix
     * case-insensitively. If several archives fill the role, a single
     * non-fallback archive wins; anything still tied stays ambiguous.
     */
    private fun matchesForRole(names: Collection<String>, role: Int): List<String> {
        val matched = names.filter { candidate ->
            roleSuffixes[role].any { suffix -> candidate.endsWith(suffix, ignoreCase = true) }
        }
        if (matched.size <= 1) return matched
        val primary = matched.filterNot { isFallbackArchive(it) }
        return if (primary.size == 1) primary else matched
    }

    fun safeName(name: String): String {
        if (name.isBlank() || name == "." || name == ".." || name.contains('/') || name.contains('\\') || name.contains(':') || name.any { it.code < 0x20 }) {
            throw IOException("Unsafe filename in selected folder")
        }
        return name
    }

    /**
     * Returns the six archive file names in engine role order, or null when the
     * folder does not contain exactly one file per role.
     */
    fun requiredArchiveSet(names: Collection<String>): List<String>? {
        val resolved = ArrayList<String>(roleSuffixes.size)
        for (role in roleSuffixes.indices) {
            val matches = matchesForRole(names, role)
            if (matches.size != 1) return null
            resolved.add(matches.single())
        }
        return resolved
    }

    /**
     * Resolves one already-resolved archive name back to its role and returns
     * the single file in the folder that fills it, or null when absent/ambiguous.
     */
    fun matchingArchiveName(names: Collection<String>, expected: String): String? {
        val role = roleSuffixes.indexOfFirst { suffixes ->
            suffixes.any { suffix -> expected.endsWith(suffix, ignoreCase = true) }
        }
        if (role < 0) return names.firstOrNull { it == expected }
        return matchesForRole(names, role).singleOrNull()
    }

    /**
     * Describes why a folder was rejected, naming the missing/ambiguous role so
     * the user can fix their folder instead of guessing.
     */
    fun describeProblem(names: Collection<String>): String {
        for (role in roleSuffixes.indices) {
            val matches = matchesForRole(names, role)
            if (matches.isEmpty()) {
                return "No *${roleSuffixes[role].first()} archive found for the ${roleNames[role]} role."
            }
            if (matches.size > 1) {
                return "Ambiguous ${roleNames[role]} role: ${matches.joinToString()}."
            }
        }
        return "The selected folder does not contain a complete TH06 1.02 archive set."
    }

    /**
     * Music is requested after the archives, as its own step, because it usually
     * lives in a different directory (the game root rather than the archive
     * folder) and a user picking one file should not have to find all seven.
     */
    fun describeMusicProblem(names: Collection<String>): String = when {
        names.none { isMusicArchive(it) } ->
            "No thbgm.dat found. It is the background-music archive that ships beside the game executable."
        names.count { isMusicArchive(it) } > 1 ->
            "More than one thbgm.dat was found: ${names.filter { isMusicArchive(it) }.joinToString()}."
        else -> "The selected file is not a usable thbgm.dat."
    }

    /**
     * A user may also select the archives one at a time, so a partial set is a
     * normal intermediate state rather than an error. These report what is still
     * missing so the picker can ask for exactly those.
     */
    fun missingRoles(names: Collection<String>): List<String> =
        roleSuffixes.indices
            .filter { matchesForRole(names, it).size != 1 }
            .map { roleNames[it] }

    /** Role name (CM/ED/IN/MD/ST/TL) a single selected file fills, or null. */
    fun roleOf(name: String): String? {
        val role = roleSuffixes.indexOfFirst { suffixes -> suffixes.any { name.endsWith(it, ignoreCase = true) } }
        return if (role < 0) null else roleNames[role]
    }
}
