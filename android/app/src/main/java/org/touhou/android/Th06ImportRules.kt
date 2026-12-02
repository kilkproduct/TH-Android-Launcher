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
     * Things that look like music and are not playable WAV data.
     *
     * `thbgm.dat` is TH07's container; TH06 never opens it, and a folder holding
     * one is a TH07 install or a repack. `thbgm.fmt` is TH07's track table. Neither
     * can be played by this engine, so neither is offered as music.
     */
    private val notMusicSuffixes = listOf("thbgm.dat", "thbgm.fmt")

    /**
     * True for a background-music track: `bgm/th06_01.wav` and the rest.
     *
     * TH06 has no music archive. It opens each track by name — `bgm/th06_01.wav`,
     * `bgm/th06_02.wav`, … — plus a `.pos` file next to each one holding its loop
     * points, and the whole of `bgm/` is the music. The importer used to look for
     * `thbgm.dat` here, which TH06 never opens, so no install ever had music and
     * the game fell back to MIDI, where it runs silently.
     */
    fun isMusicTrack(name: String): Boolean {
        if (notMusicSuffixes.any { suffix -> name.endsWith(suffix, ignoreCase = true) }) {
            return false
        }
        return MUSIC_TRACK_PATTERN.matches(name)
    }

    /**
     * True for the loop-point file that goes with a track. Copied alongside it,
     * because without it the engine cannot loop and plays the track once.
     */
    fun isMusicLoopPoints(name: String): Boolean =
        MUSIC_LOOP_PATTERN.matches(name)

    /** True for any file the importer takes from the folder's music directory. */
    fun isMusicFile(name: String): Boolean = isMusicTrack(name) || isMusicLoopPoints(name)

    /** `th06_01.wav` … `th06_99.wav`, in any case, under any prefix the folder has. */
    private val MUSIC_TRACK_PATTERN = Regex(""".*_\d{2}\.wav""", RegexOption.IGNORE_CASE)

    /** The loop points for the same tracks. */
    private val MUSIC_LOOP_PATTERN = Regex(""".*_\d{2}\.pos""", RegexOption.IGNORE_CASE)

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
     * Which roles are not filled by exactly one file.
     *
     * A folder that does not have all six is a normal thing to encounter, not an
     * error: these are reported so the message can name what is missing.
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
