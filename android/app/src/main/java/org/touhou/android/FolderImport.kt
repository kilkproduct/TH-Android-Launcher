package org.touhou.android

/**
 * What a folder selection has to contain, and what to say when it does not.
 *
 * The launcher asks for one folder instead of a sequence of individual files:
 * a real install already has everything in one place, and asking for six
 * archives one at a time was friction with no benefit. Only the files the engine
 * cannot start without are required — music is picked up when it is present and
 * never blocks Play, because the engine runs silently without it.
 *
 * Kept free of Android types so the rules can be unit-tested on the JVM. The
 * copy itself, and the archive-integrity check, live in [FolderGameImporter].
 */
internal object FolderImport {

    /** Role key for the optional saved score file. */
    private const val SCORE_ROLE = "score"

    /** One file the folder offers, and which of its folders it came from. */
    data class Candidate(val name: String, val directory: String = ".")

    /** One file the importer will copy, and where it goes. */
    data class Plan(
        /** Role key: TH06 CM/ED/IN/MD/ST/TL, or `game`/`font`/`music`/`score`. */
        val role: String,
        /** File name inside the folder. */
        val sourceName: String,
        /** Name to write in the game directory. */
        val targetName: String,
        /**
         * True when the title cannot start without it. Only these decide whether a
         * folder is usable; the rest are taken when the folder happens to have
         * them.
         */
        val required: Boolean = true,
        /**
         * Folder it came from, relative to the chosen folder ("." for the folder
         * itself, "BGM" for its music folder). Part of the identity of a file:
         * `thbgm.dat` and `BGM/thbgm.dat` are different candidates.
         */
        val directory: String = "."
    )

    /** Outcome of inspecting a folder: what to copy, or why it cannot be used. */
    sealed class Result {
        data class Ready(val plan: List<Plan>) : Result()
        data class Rejection(val reason: String) : Result()
    }

    /**
     * Builds the copy plan for [gameId] from the names present in the folder.
     *
     * Roles are decided by name because that is what the engine itself matches.
     * Whether the bytes are really archives is a separate question, answered by
     * [unreadableReason] once the copies exist.
     */
    fun plan(gameId: String, names: List<String>): Result =
        plan(gameId, names.map { name -> Candidate(name, ".") })

    /**
     * Builds the copy plan from every file the folder offers, including files
     * found in its music folder.
     *
     * Archives and the font are only looked for at the top level: that is where
     * an install keeps them, and a copy of an archive inside `BGM` would be a
     * stray file rather than the archive the engine loads. Music is looked for
     * everywhere, which is the whole point of [Candidate].
     */
    fun plan(gameId: String, candidates: List<Candidate>): Result {
        val topLevel = candidates.filter { it.directory == "." }
        val names = topLevel.map { it.name }
        val result = when (gameId) {
            "th06" -> th06Plan(names)
            "th07" -> th07Plan(names)
            else -> return Result.Rejection("$gameId is not an importable title.")
        }
        if (result !is Result.Ready) return result

        val music = musicFor(gameId, candidates)
        // Drop whatever placeholder the name-only plan had, then add the music
        // actually found, wherever it was.
        val withoutMusic = result.plan.filter { it.role != ImportSteps.STEP_MUSIC }
        return Result.Ready(withoutMusic + listOfNotNull(music))
    }

    /**
     * The music file to copy, preferring the top level over a subfolder.
     *
     * A folder that has both `thbgm.dat` and `BGM/thbgm.dat` is ambiguous only in
     * principle: the engine reads the archive by that name from the game
     * directory, so either copy is the same file. The top level wins so the
     * result is deterministic.
     */
    private fun musicFor(gameId: String, candidates: List<Candidate>): Plan? {
        val matches = candidates.filter { candidate ->
            if (gameId == "th06") Th06ImportRules.isMusicArchive(candidate.name)
            else Th07ImportRules.isMusicFile(candidate.name)
        }
        val chosen = matches.sortedWith(compareBy({ it.directory != "." }, { it.name })).firstOrNull()
            ?: return null
        return Plan(ImportSteps.STEP_MUSIC, chosen.name, chosen.name, required = false, directory = chosen.directory)
    }

    /**
     * Why a planned set of copies cannot work, given which of them could not be
     * parsed as a PBG3 archive — or null when they can.
     *
     * A single unreadable archive is tolerated: the engine may still start, and
     * refusing a whole folder over one bad file would make a playable install
     * unimportable. A folder where *every* archive is unreadable is refused,
     * because the import would otherwise look successful and then fail at launch
     * with nothing to explain it.
     */
    fun unreadableReason(plan: List<Plan>, unreadable: Set<String>): String? {
        val required = plan.filter { it.required }
        val archives = required.filter { it.sourceName in unreadable }
        if (archives.isEmpty() || archives.size < required.size) return null
        return "None of the archive files here can be read as TH06 archives " +
            "(${archives.joinToString(", ") { it.sourceName }}). Check that the copy is complete."
    }

    private fun th06Plan(names: List<String>): Result {
        // Th06ImportRules already resolves exactly one file per role, prefers a
        // primary archive over a TOLOL_* mirror, and refuses a role two files
        // claim. Reusing it keeps the import and the launch gate from disagreeing
        // about what is installed.
        val resolved = Th06ImportRules.requiredArchiveSet(names)
            ?: return Result.Rejection(
                Th06ImportRules.describeProblem(names) +
                    " Pick the folder that holds your TH06 install."
            )

        val plan = resolved.map { name -> Plan(Th06ImportRules.roleOf(name).orEmpty(), name, name) }
        return Result.Ready(plan + optionalFont(names) + scoreFile(names))
    }

    /**
     * The font, when the folder has one.
     *
     * TH06 draws its text with MS Gothic and aborts startup when it cannot open
     * it, but a Windows install keeps the font in C:\Windows\Fonts rather than
     * beside the game, so requiring it would refuse most real folders. Copy it
     * when it has been placed next to the archives; otherwise the launch reports
     * the missing font, which now reaches the screen instead of closing the app.
     */
    private fun optionalFont(names: List<String>): List<Plan> {
        val font = names.sorted().firstOrNull { FONT_NAMES.any { wanted -> it.equals(wanted, true) } }
            ?: return emptyList()
        return listOf(Plan(ImportSteps.STEP_FONT, font, font, required = false))
    }

    /**
     * The saved high-score and unlock file, when the folder has one.
     *
     * Preserves what the player already unlocked rather than starting from an
     * empty score table on a new device. Read with `isExternalResource = true`,
     * which skips the archive lookup and opens it from the data root, and absent
     * is the normal first-run state rather than a problem.
     */
    private fun scoreFile(names: List<String>): List<Plan> {
        val score = names.sorted().firstOrNull { it.equals("score.dat", ignoreCase = true) } ?: return emptyList()
        return listOf(Plan(SCORE_ROLE, score, score, required = false))
    }

    /** Font files the engine can use, primary first. */
    private val FONT_NAMES = listOf("msgothic.ttc", "NotoSansJP-Regular.ttf")

    private fun th07Plan(names: List<String>): Result {
        val game = names.firstOrNull { it.equals(Th07ImportRules.gameFile, ignoreCase = true) }
            ?: return Result.Rejection(
                "This folder has no ${Th07ImportRules.gameFile}. Pick the folder that contains your TH07 game files."
            )
        val font = names.firstOrNull { Th07ImportRules.isFontFile(it) }
            ?: return Result.Rejection(
                "This folder has no ${Th07ImportRules.fontFile}, the MS Gothic font the engine needs for " +
                    "its menu text. It is in your Windows fonts folder; copy it next to th07.dat and retry."
            )
        return Result.Ready(listOf(Plan("game", game, game), Plan(ImportSteps.STEP_FONT, font, font)))
    }

    /** Font files the engine can use, primary first. */
    private val FONT_NAMES = listOf("msgothic.ttc", "NotoSansJP-Regular.ttf")

    private fun th07Plan(names: List<String>): Result {
        val game = names.firstOrNull { it.equals(Th07ImportRules.gameFile, ignoreCase = true) }
            ?: return Result.Rejection(
                "This folder has no ${Th07ImportRules.gameFile}. Pick the folder that contains your TH07 game files."
            )
        val font = names.firstOrNull { Th07ImportRules.isFontFile(it) }
            ?: return Result.Rejection(
                "This folder has no ${Th07ImportRules.fontFile}, the MS Gothic font the engine needs for " +
                    "its menu text. It is in your Windows fonts folder; copy it next to th07.dat and retry."
            )
        return Result.Ready(listOf(Plan("game", game, game), Plan(ImportSteps.STEP_FONT, font, font)))
    }
}
