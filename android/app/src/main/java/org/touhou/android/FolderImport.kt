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
        val required: Boolean = true,
        /**
         * Folder it came from, relative to the chosen folder ("." for the folder
         * itself, "BGM" for its music folder). Part of a file's identity: music is
         * taken from either, while archives are only taken from the top level.
         */
        val directory: String = "."
    )

    /** One file the folder offers, and which of its folders it came from. */
    data class Candidate(val name: String, val directory: String = ".")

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
        planForFolder(gameId, names.map { name -> Candidate(name, ".") })

    /**
     * Builds the copy plan from every file the folder offers, including those in
     * its music folder.
     *
     * Archives, the font and the score file are only looked for at the top level:
     * that is where an install keeps them, and an archive inside `BGM` is a stray
     * copy rather than the one the engine opens. Music is looked for in both,
     * because real installs put it in either place.
     */
    fun planForFolder(gameId: String, candidates: List<Candidate>): Result {
        if (gameId == "th08") return Th08ImportRules.planFolder(candidates)
        if (gameId == "th09") return Th09ImportRules.planFolder(candidates)
        if (gameId == "th10") return Th10ImportRules.planFolder(candidates)
        if (gameId == "th11") return Th11ImportRules.planFolder(candidates)
        if (gameId == "th12") return Th12ImportRules.planFolder(candidates)
        if (gameId == "th13") return Th13ImportRules.planFolder(candidates)
        if (gameId == "th14") return Th14ImportRules.planFolder(candidates)
        if (gameId == "th15") return Th15ImportRules.planFolder(candidates)
        if (gameId == "th16") return Th16ImportRules.planFolder(candidates)
        if (gameId == "th17") return Th17ImportRules.planFolder(candidates)
        if (gameId == "th18") return Th18ImportRules.planFolder(candidates)
        if (gameId == "th19") return Th19ImportRules.planFolder(candidates)
        if (gameId == "th20") return Th20ImportRules.planFolder(candidates)
        val names = candidates.filter { it.directory == "." }.map { it.name }
        val base = when (gameId) {
            "th06" -> th06Plan(names)
            "th07" -> th07Plan(names)
            "th075" -> th075Plan(names)
            "th095" -> th095Plan(names)
            else -> return Result.Rejection("$gameId is not an importable title.")
        }
        if (base !is Result.Ready) return base
        return Result.Ready(base.plan.filter { it.role != ImportSteps.STEP_MUSIC } + musicFor(gameId, candidates))
    }

    /**
     * The music to copy, as zero or more entries in the plan.
     *
     * The two titles keep their music differently, so they are handled
     * differently:
     *
     *  - TH06 has no music archive. It opens `bgm/th06_01.wav` and its siblings by
     *    name, so every track and its loop-point file are copied, each one landing
     *    flat in the game directory. Flattening is deliberate: the Android storage
     *    adapter indexes that one directory, so a track left inside a `bgm`
     *    subdirectory would not be found, and the game would play silently.
     *  - TH07 streams from the `thbgm.dat` archive, which the engine opens by that
     *    name from the game directory.
     *
     * A folder that keeps its music in `BGM/` is the normal layout, which is why
     * both the folder itself and its music directory are searched.
     */
    private fun musicFor(gameId: String, candidates: List<Candidate>): List<Plan> {
        if (gameId == "th06") {
            // Top level first, so a folder that keeps the tracks beside the
            // archives wins over a second copy under BGM/.
            return candidates
                .filter { Th06ImportRules.isMusicFile(it.name) }
                .sortedWith(compareBy({ it.directory != "." }, { it.name }))
                .distinctBy { it.name }
                .map { candidate ->
                    Plan(
                        role = ImportSteps.STEP_MUSIC,
                        sourceName = candidate.name,
                        targetName = candidate.name,
                        required = false,
                        directory = candidate.directory
                    )
                }
        }
        // TH07 keeps its music in two halves: the archive holds the audio, and
        // bgm/thbgm.fmt holds the table that names the tracks. Without the table the
        // archive cannot be played, so it is not installed -- but it is no longer a
        // reason to refuse the folder either. The engine runs without music (it says
        // so in the report), and a game that plays is worth more than a strict import.
        val hasLooseTable = candidates.any { Th07ImportRules.isMusicTableFile(it.name) }
        val hasArchive = candidates.any { Th07ImportRules.isMusicFile(it.name) }
        if (hasArchive && !hasLooseTable) return emptyList()
        val chosen = candidates
            .filter { Th07ImportRules.isMusicAsset(it.name) }
            .sortedWith(compareBy({ it.directory != "." }, { it.name }))
        return chosen
            .distinctBy { it.name }
            .map { candidate ->
                Plan(
                    role = ImportSteps.STEP_MUSIC,
                    sourceName = candidate.name,
                    targetName = candidate.name,
                    required = false,
                    directory = candidate.directory
                )
            }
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
        // Music is added by plan(gameId, candidates), which also looks in the
        // folder's music directory. Adding it here would only be overridden.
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
        // The font is optional here: the app ships one and writes it where the
        // engine looks, so refusing a folder without MS Gothic would reject a
        // folder that plays perfectly. A font in the folder is still taken and
        // preferred, because it is the original face.
        val font = names.firstOrNull { Th07ImportRules.isFontFile(it) }
        val plans = buildList {
            add(Plan("game", game, game))
            // Not `required`: a launch must never be blocked on it, and the
            // readiness gate reads this flag.
            if (font != null) add(Plan(ImportSteps.STEP_FONT, font, font, required = false))
        }
        return Result.Ready(plans)
    }

    /** TH07.5 takes any .dat archives found at the top level of the chosen folder. */
    private fun th075Plan(names: List<String>): Result {
        val archives = names.filter { it.endsWith(".dat", ignoreCase = true) }
        if (archives.isEmpty()) {
            return Result.Rejection(
                "This folder has no .dat archive. Pick the folder that contains your TH07.5 game files."
            )
        }
        val plans = archives.map { Plan("game", it, it) }
        return Result.Ready(plans)
    }

    /**
     * TH09.5 takes its two engine archives by exact name, plus the config, score
     * and replay files when the folder has them.
     *
     * The upstream engine is explicit that it needs `th095.dat` and `thbgm.dat`
     * and opens both by name, so a folder without either is refused here with the
     * names in the message rather than after a failed launch.
     */
    private fun th095Plan(names: List<String>): Result {
        val byLowerName = names.associateBy { it.lowercase() }
        val missing = TH095_REQUIRED.filter { !byLowerName.containsKey(it) }
        if (missing.isNotEmpty()) {
            return Result.Rejection(
                "This folder is missing ${missing.joinToString(" and ")}. Pick the folder " +
                    "that contains your TH09.5 game files: the engine needs both archives."
            )
        }
        val plans = (TH095_REQUIRED + TH095_OPTIONAL)
            .filter { byLowerName.containsKey(it) }
            .map { key -> val name = byLowerName.getValue(key); Plan("game", name, name) }
        return Result.Ready(plans)
    }

    /** The archives the engine opens by name; neither is optional. */
    private val TH095_REQUIRED = listOf("th095.dat", "thbgm.dat")

    /** Config, score and replay-adjacent files copied when present. */
    private val TH095_OPTIONAL = listOf("th095.cfg", "scoreth095.dat")
}
