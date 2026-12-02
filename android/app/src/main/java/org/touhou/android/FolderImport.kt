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
        val required: Boolean = true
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
        when (gameId) {
            "th06" -> th06Plan(names)
            "th07" -> th07Plan(names)
            else -> Result.Rejection("$gameId is not an importable title.")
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
        return Result.Ready(
            plan + optionalFont(names) + optionalMusic(names, Th06ImportRules::isMusicArchive) + scoreFile(names)
        )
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
        val plan = mutableListOf(Plan("game", game, game), Plan(ImportSteps.STEP_FONT, font, font))
        return Result.Ready(plan + optionalMusic(names, Th07ImportRules::isMusicFile))
    }

    /**
     * The music file, when the folder has one. Music is optional: the engine runs
     * silently without it, so its absence is never a rejection. Sorted so a folder
     * with two spellings of the same file still produces the same plan.
     */
    private fun optionalMusic(names: List<String>, matches: (String) -> Boolean): List<Plan> {
        val music = names.sorted().firstOrNull(matches) ?: return emptyList()
        return listOf(Plan(ImportSteps.STEP_MUSIC, music, music, required = false))
    }
}
