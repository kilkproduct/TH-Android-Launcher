package org.touhou.android

import android.content.ContentResolver
import android.net.Uri
import android.provider.DocumentsContract
import java.io.File
import java.io.IOException

/**
 * Copies a game folder into the app's private storage in one selection.
 *
 * A real install is already one folder: the archives sit next to the executable
 * and the music sits beside them. Asking for them one at a time was friction
 * without a benefit, so the launcher opens a folder picker and this copies what
 * the engine needs out of it.
 *
 * Which archive is which is decided by name, because that is what the engine
 * itself matches on: real installs spell the same archive 紅魔郷IN.DAT,
 * KOUMAKYO_IN.dat, th06c_IN.DAT or TOLOL_TL.DAT, and all of those are accepted.
 * The PBG3 index is then read from each copy to catch a file whose name matches
 * but whose contents are not an archive.
 *
 * Only the files the engine cannot start without are required. Music is copied
 * when it is present and is never asked for separately, because the engine runs
 * silently without it.
 */
internal class FolderGameImporter(private val resolver: ContentResolver) {

    sealed class Outcome {
        /**
         * [names] are the files written. [musicIncluded] distinguishes a folder
         * that had playable music from one that did not, so the launcher can say
         * which state Play will be in instead of leaving it to be discovered.
         */
        data class Installed(
            val names: List<String>,
            val musicIncluded: Boolean,
            /** True when TH06 was installed without the font it draws text with. */
            val missingFont: Boolean = false,
            /**
             * Set when a music file was installed whose header is not an archive
             * format this build reads.
             *
             * The file is kept: the engine, not the importer, decides what it can
             * play, and the container differs by title. The player is told which file
             * it was, because a silent game is otherwise indistinguishable from one
             * with no music at all.
             */
            val musicNote: String? = null,
        ) : Outcome()

        /** Nothing was written. [reason] is shown to the player as-is. */
        data class Rejected(val reason: String) : Outcome()
    }

    /**
     * Imports the folder at [treeUri] for [gameId].
     *
     * Everything is copied to a temporary name and only moved into place once the
     * whole folder has been read, so a failure halfway through cannot leave a
     * half-installed game that looks complete. A file that is already installed is
     * left alone unless the folder holds a different copy, so re-opening the
     * picker costs no copy at all in the common case.
     */
    fun import(gameId: String, treeUri: Uri, gamesRoot: File): Outcome {
        require(
            gameId == "th06" || gameId == "th07" || gameId == "th08" ||
                gameId == "th09" || gameId == "th10" || gameId == "th11" ||
                gameId == "th12" || gameId == "th13" || gameId == "th14" ||
                gameId == "th15" || gameId == "th16" || gameId == "th17" ||
                gameId == "th18" || gameId == "th19" || gameId == "th20" ||
                gameId == "th075" || gameId == "th095"
        ) {
            "Unsupported title $gameId"
        }
        val documents = listFolder(treeUri, gameId)
        if (documents.isEmpty()) {
            return Outcome.Rejected("That folder is empty or cannot be read. Pick the folder with your game files.")
        }
        val candidates = documents.map { FolderImport.Candidate(it.name, it.directory) }
        val plan = when (val result = FolderImport.planForFolder(gameId, candidates)) {
            is FolderImport.Result.Rejection -> return Outcome.Rejected(result.reason)
            is FolderImport.Result.Ready -> result.plan
            else -> throw IllegalStateException("Unexpected import result: $result")
        }

        val target = File(File(gamesRoot, "games"), gameId)
        if (!target.isDirectory && !target.mkdirs()) {
            throw IOException("Cannot create the private game directory")
        }
        // By folder and name: the plan says which file to take, and the same name
        // can exist both at the top level and in the music folder.
        val sourceByLocation = documents.associateBy { entry -> entry.directory to entry.name }
        val existing = target.listFiles()?.filter { it.isFile }?.associateBy { it.name }.orEmpty()

        val staged = mutableListOf<Pair<File, File>>() // temp -> final
        val kept = mutableListOf<String>()
        // Music files this build could not identify by header. Installed all the same;
        // see [Outcome.Installed.musicNote].
        val unverifiedMusic = mutableListOf<String>()
        try {
            for (step in plan) {
                val location = if (step.directory == ".") step.sourceName else "${step.directory}/${step.sourceName}"
                val uri = sourceByLocation[step.directory to step.sourceName]?.uri
                    ?: return discardAndReject(staged, "$location disappeared while it was being read.")
                val destination = File(target, step.targetName)
                val offeredSize = sizeOf(uri)
                val already = existing[step.targetName]
                val needsTh10Repair = gameId == "th10" &&
                    already != null &&
                    Th10ImportRules.isContentName(step.targetName) &&
                    !Th10InstallValidation.isValidContentFile(already)
                val needsTh11Repair = gameId == "th11" &&
                    already != null &&
                    Th11ImportRules.isContentName(step.targetName) &&
                    !Th11InstallValidation.isValidContentFile(already)
                val needsTh12Repair = gameId == "th12" &&
                    already != null && (
                        (Th12ImportRules.isContentName(step.targetName) &&
                            !Th12InstallValidation.isValidContentFile(already)) ||
                            (Th12ImportRules.isExecutableName(step.targetName) &&
                                !Th12InstallValidation.isValidExecutableFile(already))
                        )
                val needsTh13Repair = gameId == "th13" &&
                    already != null &&
                    Th13ImportRules.isContentName(step.targetName) &&
                    !Th13InstallValidation.isValidContentFile(already)
                val needsTh14Repair = gameId == "th14" &&
                    already != null &&
                    Th14ImportRules.isContentName(step.targetName) &&
                    !Th14InstallValidation.isValidContentFile(already)
                val needsTh15Repair = gameId == "th15" &&
                    already != null &&
                    Th15ImportRules.isContentName(step.targetName) &&
                    !Th15InstallValidation.isValidContentFile(already)
                val needsTh16Repair = gameId == "th16" &&
                    already != null &&
                    Th16ImportRules.isContentName(step.targetName) &&
                    !Th16InstallValidation.isValidContentFile(already)
                val needsTh17Repair = gameId == "th17" &&
                    already != null &&
                    Th17ImportRules.isContentName(step.targetName) &&
                    !Th17InstallValidation.isValidContentFile(already)
                val needsTh18Repair = gameId == "th18" &&
                    already != null &&
                    Th18ImportRules.isContentName(step.targetName) &&
                    !Th18InstallValidation.isValidContentFile(already)
                val needsTh19Repair = gameId == "th19" &&
                    already != null &&
                    Th19ImportRules.isContentName(step.targetName) &&
                    !Th19InstallValidation.isValidContentFile(already)
                val needsTh20Repair = gameId == "th20" &&
                    already != null &&
                    Th20ImportRules.isContentName(step.targetName) &&
                    !Th20InstallValidation.isValidContentFile(already)
                if (already != null && !needsTh10Repair && !needsTh11Repair && !needsTh12Repair &&
                    !needsTh13Repair && !needsTh14Repair && !needsTh15Repair && !needsTh16Repair &&
                    !needsTh17Repair && !needsTh18Repair && !needsTh19Repair && !needsTh20Repair &&
                    already.length() > 0L && already.length() == offeredSize
                ) {
                    // Same name and same size: the installed copy is already this
                    // file, so there is nothing to rewrite.
                    kept += already.name
                    continue
                }
                val temp = File(target, ".incoming-${step.targetName}")
                // Tracked before the copy starts, so a failure mid-copy still
                // leaves nothing behind.
                staged += temp to destination
                val input = resolver.openInputStream(uri)
                    ?: return discardAndReject(staged, "$location could not be opened.")
                input.use { source -> temp.outputStream().use { output -> source.copyTo(output) } }
            }
        } catch (failure: Exception) {
            discard(staged)
            throw failure
        }

        val unreadable = if (gameId == "th06") verifyArchives(staged) else emptySet()
        FolderImport.unreadableReason(plan, unreadable)?.let { reason ->
            discard(staged)
            return Outcome.Rejected(reason)
        }

        if (gameId == "th08") {
            for (pair in staged) {
                val (temp, destination) = pair
                when {
                    Th08ImportRules.isContentName(destination.name) -> {
                        if (!Th08InstallValidation.isValidContentFile(temp)) {
                            discard(staged)
                            return Outcome.Rejected(
                                "${destination.name} is not a valid Touhou 8 (v1.00d) archive. " +
                                    "Pick a folder containing th08.dat (PBGZ) or th08.pak."
                            )
                        }
                    }
                    Th08ImportRules.isBgmName(destination.name) -> {
                        // Music is installed as found. The engine, not the importer, is the
                        // authority on what it can play: the container differs by title and
                        // build (ZWAV for most, Ogg for TH13, raw PCM beside a .fmt for TH16).
                        // A header this build does not recognise is reported at the end of the
                        // import and never deleted -- deleting it is what let an import that
                        // had just copied thbgm.dat say the folder held no music.
                        if (!Th08InstallValidation.isValidBgmFile(temp)) {
                            unverifiedMusic += destination.name
                        }
                    }
                    destination.name.equals(Th08ImportRules.FONT_FILE, ignoreCase = true) -> {
                        if (!Th08InstallValidation.isValidFontFile(temp)) {
                            discard(staged)
                            return Outcome.Rejected(
                                "${destination.name} is not a valid TrueType/OpenType font file."
                            )
                        }
                    }
                }
            }
        }

        if (gameId == "th09") {
            for (pair in staged) {
                val (temp, destination) = pair
                when {
                    Th09ImportRules.isContentName(destination.name) -> {
                        if (!Th09InstallValidation.isValidContentFile(temp)) {
                            discard(staged)
                            return Outcome.Rejected(
                                "${destination.name} is not a valid Touhou 9 (v1.50a) archive. " +
                                    "Pick a folder containing th09.dat (PBGZ)."
                            )
                        }
                    }
                    Th09ImportRules.isBgmName(destination.name) -> {
                        // Music is installed as found. The engine, not the importer, is the
                        // authority on what it can play: the container differs by title and
                        // build (ZWAV for most, Ogg for TH13, raw PCM beside a .fmt for TH16).
                        // A header this build does not recognise is reported at the end of the
                        // import and never deleted -- deleting it is what let an import that
                        // had just copied thbgm.dat say the folder held no music.
                        if (!Th09InstallValidation.isValidBgmFile(temp)) {
                            unverifiedMusic += destination.name
                        }
                    }
                    destination.name.equals(Th09ImportRules.FONT_FILE, ignoreCase = true) -> {
                        if (!Th09InstallValidation.isValidFontFile(temp)) {
                            discard(staged)
                            return Outcome.Rejected(
                                "${destination.name} is not a valid TrueType/OpenType font file."
                            )
                        }
                    }
                }
            }
        }

        if (gameId == "th10") {
            for (pair in staged) {
                val (temp, destination) = pair
                when {
                    Th10ImportRules.isContentName(destination.name) -> {
                        if (!Th10InstallValidation.isValidContentFile(temp)) {
                            discard(staged)
                            return Outcome.Rejected(
                                "${destination.name} is not a valid Touhou 10 (v1.00a) archive. " +
                                    "Pick a folder containing th10.dat (THA1)."
                            )
                        }
                    }
                    Th10ImportRules.isBgmName(destination.name) -> {
                        // Music is installed as found. The engine, not the importer, is the
                        // authority on what it can play: the container differs by title and
                        // build (ZWAV for most, Ogg for TH13, raw PCM beside a .fmt for TH16).
                        // A header this build does not recognise is reported at the end of the
                        // import and never deleted -- deleting it is what let an import that
                        // had just copied thbgm.dat say the folder held no music.
                        if (!Th10InstallValidation.isValidBgmFile(temp)) {
                            unverifiedMusic += destination.name
                        }
                    }
                    destination.name.equals(Th10ImportRules.FONT_FILE, ignoreCase = true) -> {
                        if (!Th10InstallValidation.isValidFontFile(temp)) {
                            discard(staged)
                            return Outcome.Rejected(
                                "${destination.name} is not a valid TrueType/OpenType font file."
                            )
                        }
                    }
                }
            }
        }

        if (gameId == "th11") {
            for (pair in staged) {
                val (temp, destination) = pair
                when {
                    Th11ImportRules.isContentName(destination.name) -> {
                        if (!Th11InstallValidation.isValidContentFile(temp)) {
                            discard(staged)
                            return Outcome.Rejected(
                                "${destination.name} is not a valid Touhou 11 (v1.00a) archive. " +
                                    "Pick a folder containing th11.dat (THA1)."
                            )
                        }
                    }
                    Th11ImportRules.isBgmName(destination.name) -> {
                        // Music is installed as found. The engine, not the importer, is the
                        // authority on what it can play: the container differs by title and
                        // build (ZWAV for most, Ogg for TH13, raw PCM beside a .fmt for TH16).
                        // A header this build does not recognise is reported at the end of the
                        // import and never deleted -- deleting it is what let an import that
                        // had just copied thbgm.dat say the folder held no music.
                        if (!Th11InstallValidation.isValidBgmFile(temp)) {
                            unverifiedMusic += destination.name
                        }
                    }
                    Th11ImportRules.isAnyFontName(destination.name) -> {
                        if (!Th11InstallValidation.isValidFontFile(temp)) {
                            discard(staged)
                            return Outcome.Rejected(
                                "${destination.name} is not a valid TrueType/OpenType font file."
                            )
                        }
                    }
                }
            }
        }

        if (gameId == "th12") {
            for (pair in staged) {
                val (temp, destination) = pair
                when {
                    Th12ImportRules.isContentName(destination.name) -> {
                        if (!Th12InstallValidation.isValidContentFile(temp)) {
                            discard(staged)
                            return Outcome.Rejected(
                                "${destination.name} is not a valid Touhou 12 (v1.00b) archive. " +
                                    "Pick the folder containing your Touhou 12 game files."
                            )
                        }
                    }
                    Th12ImportRules.isExecutableName(destination.name) -> {
                        if (!Th12InstallValidation.isValidExecutableFile(temp)) {
                            discard(staged)
                            return Outcome.Rejected(
                                "${destination.name} is not a valid Touhou 12 v1.00b executable. " +
                                    "Pick the folder containing your Touhou 12 v1.00b game files."
                            )
                        }
                    }
                    Th12ImportRules.isBgmName(destination.name) -> {
                        // Music is installed as found. The engine, not the importer, is the
                        // authority on what it can play: the container differs by title and
                        // build (ZWAV for most, Ogg for TH13, raw PCM beside a .fmt for TH16).
                        // A header this build does not recognise is reported at the end of the
                        // import and never deleted -- deleting it is what let an import that
                        // had just copied thbgm.dat say the folder held no music.
                        if (!Th12InstallValidation.isValidBgmFile(temp)) {
                            unverifiedMusic += destination.name
                        }
                    }
                    Th12ImportRules.isAnyFontName(destination.name) -> {
                        if (!Th12InstallValidation.isValidFontFile(temp)) {
                            discard(staged)
                            return Outcome.Rejected(
                                "${destination.name} is not a valid TrueType/OpenType font file."
                            )
                        }
                    }
                }
            }
        }

        if (gameId == "th13") {
            for (pair in staged) {
                val (temp, destination) = pair
                when {
                    Th13ImportRules.isContentName(destination.name) -> {
                        if (!Th13InstallValidation.isValidContentFile(temp)) {
                            discard(staged)
                            return Outcome.Rejected(
                                "${destination.name} is not a valid Touhou 13 (v1.00c) archive. " +
                                    "Pick the folder containing your Touhou 13 game files."
                            )
                        }
                    }
                    Th13ImportRules.isBgmName(destination.name) -> {
                        // Music is installed as found. The engine, not the importer, is the
                        // authority on what it can play: the container differs by title and
                        // build (ZWAV for most, Ogg for TH13, raw PCM beside a .fmt for TH16).
                        // A header this build does not recognise is reported at the end of the
                        // import and never deleted -- deleting it is what let an import that
                        // had just copied thbgm.dat say the folder held no music.
                        if (!Th13InstallValidation.isValidBgmFile(temp)) {
                            unverifiedMusic += destination.name
                        }
                    }
                    Th13ImportRules.isFontName(destination.name) -> {
                        if (!Th13InstallValidation.isValidFontFile(temp)) {
                            discard(staged)
                            return Outcome.Rejected(
                                "${destination.name} is not a valid TrueType/OpenType font file."
                            )
                        }
                    }
                }
            }
        }

        if (gameId == "th14") {
            for (pair in staged) {
                val (temp, destination) = pair
                when {
                    Th14ImportRules.isContentName(destination.name) -> {
                        if (!Th14InstallValidation.isValidContentFile(temp)) {
                            discard(staged)
                            return Outcome.Rejected(
                                "${destination.name} is not a valid Touhou 14 (v1.00b) archive. " +
                                    "Pick the folder containing your Touhou 14 game files."
                            )
                        }
                    }
                    Th14ImportRules.isBgmName(destination.name) -> {
                        // Music is installed as found. The engine, not the importer, is the
                        // authority on what it can play: the container differs by title and
                        // build (ZWAV for most, Ogg for TH13, raw PCM beside a .fmt for TH16).
                        // A header this build does not recognise is reported at the end of the
                        // import and never deleted -- deleting it is what let an import that
                        // had just copied thbgm.dat say the folder held no music.
                        if (!Th14InstallValidation.isValidBgmFile(temp)) {
                            unverifiedMusic += destination.name
                        }
                    }
                    Th14ImportRules.isFontName(destination.name) -> {
                        if (!Th14InstallValidation.isValidFontFile(temp)) {
                            discard(staged)
                            return Outcome.Rejected(
                                "${destination.name} is not a valid TrueType/OpenType font file."
                            )
                        }
                    }
                }
            }
        }

        if (gameId == "th15") {
            for (pair in staged) {
                val (temp, destination) = pair
                when {
                    Th15ImportRules.isContentName(destination.name) -> {
                        if (!Th15InstallValidation.isValidContentFile(temp)) {
                            discard(staged)
                            return Outcome.Rejected(
                                "${destination.name} is not a valid Touhou 15 (v1.00b) archive. " +
                                    "Pick the folder containing your Touhou 15 game files."
                            )
                        }
                    }
                    Th15ImportRules.isBgmName(destination.name) -> {
                        // Music is installed as found. The engine, not the importer, is the
                        // authority on what it can play: the container differs by title and
                        // build (ZWAV for most, Ogg for TH13, raw PCM beside a .fmt for TH16).
                        // A header this build does not recognise is reported at the end of the
                        // import and never deleted -- deleting it is what let an import that
                        // had just copied thbgm.dat say the folder held no music.
                        if (!Th15InstallValidation.isValidBgmFile(temp)) {
                            unverifiedMusic += destination.name
                        }
                    }
                    Th15ImportRules.isFontName(destination.name) -> {
                        if (!Th15InstallValidation.isValidFontFile(temp)) {
                            discard(staged)
                            return Outcome.Rejected(
                                "${destination.name} is not a valid TrueType/OpenType font file."
                            )
                        }
                    }
                }
            }
        }

        if (gameId == "th16") {
            for (pair in staged) {
                val (temp, destination) = pair
                when {
                    Th16ImportRules.isContentName(destination.name) -> {
                        if (!Th16InstallValidation.isValidContentFile(temp)) {
                            discard(staged)
                            return Outcome.Rejected(
                                "${destination.name} is not a valid Touhou 16 (v1.00a) archive. " +
                                    "Pick the folder containing your Touhou 16 game files."
                            )
                        }
                    }
                    Th16ImportRules.isBgmName(destination.name) -> {
                        // Music is installed as found. The engine, not the importer, is the
                        // authority on what it can play: the container differs by title and
                        // build (ZWAV for most, Ogg for TH13, raw PCM beside a .fmt for TH16).
                        // A header this build does not recognise is reported at the end of the
                        // import and never deleted -- deleting it is what let an import that
                        // had just copied thbgm.dat say the folder held no music.
                        if (!Th16InstallValidation.isValidBgmFile(temp)) {
                            unverifiedMusic += destination.name
                        }
                    }
                    Th16ImportRules.isFontName(destination.name) -> {
                        if (!Th16InstallValidation.isValidFontFile(temp)) {
                            discard(staged)
                            return Outcome.Rejected(
                                "${destination.name} is not a valid TrueType/OpenType font file."
                            )
                        }
                    }
                }
            }
        }

        if (gameId == "th17") {
            for (pair in staged) {
                val (temp, destination) = pair
                when {
                    Th17ImportRules.isContentName(destination.name) -> {
                        if (!Th17InstallValidation.isValidContentFile(temp)) {
                            discard(staged)
                            return Outcome.Rejected(
                                "${destination.name} is not a valid Touhou 17 (v1.00b) archive. " +
                                    "Pick the folder containing your Touhou 17 game files."
                            )
                        }
                    }
                    Th17ImportRules.isBgmName(destination.name) -> {
                        // Music is installed as found. The engine, not the importer, is the
                        // authority on what it can play: the container differs by title and
                        // build (ZWAV for most, Ogg for TH13, raw PCM beside a .fmt for TH16).
                        // A header this build does not recognise is reported at the end of the
                        // import and never deleted -- deleting it is what let an import that
                        // had just copied thbgm.dat say the folder held no music.
                        if (!Th17InstallValidation.isValidBgmFile(temp)) {
                            unverifiedMusic += destination.name
                        }
                    }
                    Th17ImportRules.isFontName(destination.name) -> {
                        if (!Th17InstallValidation.isValidFontFile(temp)) {
                            discard(staged)
                            return Outcome.Rejected(
                                "${destination.name} is not a valid TrueType/OpenType font file."
                            )
                        }
                    }
                }
            }
        }

        if (gameId == "th20") {
            for (pair in staged) {
                val (temp, destination) = pair
                when {
                    Th20ImportRules.isContentName(destination.name) -> {
                        if (!Th20InstallValidation.isValidContentFile(temp)) {
                            discard(staged)
                            return Outcome.Rejected(
                                "${destination.name} is not a valid Touhou 20 (v1.00a) archive. " +
                                    "Pick the folder containing your Touhou 20 game files."
                            )
                        }
                    }
                    Th20ImportRules.isBgmName(destination.name) -> {
                        // Music is installed as found. The engine, not the importer, is the
                        // authority on what it can play: the container differs by title and
                        // build (ZWAV for most, Ogg for TH13, raw PCM beside a .fmt for TH16).
                        // A header this build does not recognise is reported at the end of the
                        // import and never deleted -- deleting it is what let an import that
                        // had just copied thbgm.dat say the folder held no music.
                        if (!Th20InstallValidation.isValidBgmFile(temp)) {
                            unverifiedMusic += destination.name
                        }
                    }
                    Th20ImportRules.isFontName(destination.name) -> {
                        if (!Th20InstallValidation.isValidFontFile(temp)) {
                            discard(staged)
                            return Outcome.Rejected(
                                "${destination.name} is not a valid TrueType/OpenType font file."
                            )
                        }
                    }
                }
            }
        }

        if (gameId == "th18") {
            for (pair in staged) {
                val (temp, destination) = pair
                when {
                    Th18ImportRules.isContentName(destination.name) -> {
                        if (!Th18InstallValidation.isValidContentFile(temp)) {
                            discard(staged)
                            return Outcome.Rejected(
                                "${destination.name} is not a valid Touhou 18 archive. " +
                                    "Pick the folder containing your Touhou 18 game files."
                            )
                        }
                    }
                    Th18ImportRules.isBgmName(destination.name) -> {
                        // Music is installed as found. The engine, not the importer, is the
                        // authority on what it can play: the container differs by title and
                        // build (ZWAV for most, Ogg for TH13, raw PCM beside a .fmt for TH16).
                        // A header this build does not recognise is reported at the end of the
                        // import and never deleted -- deleting it is what let an import that
                        // had just copied thbgm.dat say the folder held no music.
                        if (!Th18InstallValidation.isValidBgmFile(temp)) {
                            unverifiedMusic += destination.name
                        }
                    }
                    Th18ImportRules.isFontName(destination.name) -> {
                        if (!Th18InstallValidation.isValidFontFile(temp)) {
                            discard(staged)
                            return Outcome.Rejected(
                                "${destination.name} is not a valid TrueType/OpenType font file."
                            )
                        }
                    }
                }
            }
        }

        if (gameId == "th19") {
            for (pair in staged) {
                val (temp, destination) = pair
                when {
                    Th19ImportRules.isContentName(destination.name) -> {
                        if (!Th19InstallValidation.isValidContentFile(temp)) {
                            discard(staged)
                            return Outcome.Rejected(
                                "${destination.name} is not a valid Touhou 19 archive. " +
                                    "Pick the folder containing your Touhou 19 game files."
                            )
                        }
                    }
                    Th19ImportRules.isBgmName(destination.name) -> {
                        // Music is installed as found. The engine, not the importer, is the
                        // authority on what it can play: the container differs by title and
                        // build (ZWAV for most, Ogg for TH13, raw PCM beside a .fmt for TH16).
                        // A header this build does not recognise is reported at the end of the
                        // import and never deleted -- deleting it is what let an import that
                        // had just copied thbgm.dat say the folder held no music.
                        if (!Th19InstallValidation.isValidBgmFile(temp)) {
                            unverifiedMusic += destination.name
                        }
                    }
                    Th19ImportRules.isFontName(destination.name) -> {
                        if (!Th19InstallValidation.isValidFontFile(temp)) {
                            discard(staged)
                            return Outcome.Rejected(
                                "${destination.name} is not a valid TrueType/OpenType font file."
                            )
                        }
                    }
                }
            }
        }

        // Move into place only now that every file was read and looked at.
        for ((temp, destination) in staged) {
            if (destination.exists() && !destination.delete()) {
                discard(staged)
                throw IOException("Cannot replace ${destination.name}")
            }
            if (!temp.renameTo(destination)) {
                discard(staged)
                throw IOException("Cannot install ${destination.name}")
            }
        }
        val installed = kept + staged.map { it.second.name }
        return Outcome.Installed(
            names = installed.sorted(),
            musicIncluded = when (gameId) {
                // TH06's music is one file per track; TH07's is an archive plus
                // the table the engine reads before it will start. Reporting
                // "music installed" for an archive without its table would be a
                // promise the launch cannot keep.
                "th06" -> installed.any { Th06ImportRules.isMusicTrack(it) }
                "th07" -> installed.any { Th07ImportRules.isMusicFile(it) } &&
                    installed.any { Th07ImportRules.isMusicTableFile(it) }
                "th08" -> installed.any { Th08ImportRules.isBgmName(it) }
                "th09" -> installed.any { Th09ImportRules.isBgmName(it) }
                "th10" -> installed.any { Th10ImportRules.isBgmName(it) }
                "th11" -> installed.any { Th11ImportRules.isBgmName(it) }
                "th12" -> installed.any { Th12ImportRules.isBgmName(it) }
                "th13" -> installed.any { Th13ImportRules.isBgmName(it) }
                "th14" -> installed.any { Th14ImportRules.isBgmName(it) }
                "th15" -> installed.any { Th15ImportRules.isBgmName(it) }
                "th16" -> installed.any { Th16ImportRules.isBgmName(it) }
                "th17" -> installed.any { Th17ImportRules.isBgmName(it) }
                "th18" -> installed.any { Th18ImportRules.isBgmName(it) }
                "th19" -> installed.any { Th19ImportRules.isBgmName(it) }
                "th20" -> installed.any { Th20ImportRules.isBgmName(it) }
                "th075" -> installed.any { it.endsWith(".dat", ignoreCase = true) }
                "th095" -> installed.any { it.equals("thbgm.dat", ignoreCase = true) }
                else -> false
            },
            missingFont = gameId == "th06" && plan.none { it.role == ImportSteps.STEP_FONT },
            musicNote = unverifiedMusic.distinct().takeIf { it.isNotEmpty() }?.let { names ->
                names.joinToString() + " is not a music archive this build recognises, so it " +
                    "was installed but may not play. That file is why the game can be silent."
            },
        )
    }

    /** One file the folder offers: where to read it, and what it is called. */
    private data class Entry(
        val uri: Uri,
        val name: String,
        /**
         * Directory it came from, relative to the chosen folder ("." for the
         * folder itself, "BGM" for its music folder). A file's role depends on
         * this, because `bgm/th06.wav` is background music while `th06.wav` in
         * the root is not.
         *
         * The wrapper-folder descent in [listFolder] deliberately reports "."
         * for the files it finds one level down: the plan treats them as the
         * game's top level so a folder that extracted into `Touhou 10 - .../`
         * still imports, and the price is only that an error message names the
         * file without its wrapper. Do not "correct" it to the wrapper's name,
         * which would make those files look like a music folder and drop them.
         */
        val directory: String
    )

    /**
     * The files the chosen folder offers, top level plus its music folder.
     *
     * A TH06/TH07 install keeps the archives at the top level and puts the
     * background music either beside them or in a `BGM`/`bgm` subfolder, where
     * `bgm/th06.wav` is the track the engine plays by that route. Both layouts
     * are read, because a folder that has the music in `BGM` is a correct
     * install and refusing it would be wrong.
     *
     * Nothing else is descended into: recursing the whole tree would copy
     * unrelated subfolders wholesale, and no other folder holds game data.
     */
    private fun listFolder(treeUri: Uri, gameId: String): List<Entry> {
        val rootId = DocumentsContract.getTreeDocumentId(treeUri)
        val (rootFiles, rootDirectories) = listChildren(treeUri, rootId, ".")
        if (gameId == "th10" && rootFiles.none { Th10ImportRules.isAnyContentCandidateName(it.name) }) {
            // Moriya Shrine and other archive downloads often extract with one extra
            // wrapper folder (e.g. `Touhou 10 - Mountain of Faith/th10.dat`). If the
            // chosen folder has no th10*.dat at root, check immediate game subfolders
            // one level deep (skipping thcrap/music/replay/snapshot folders).
            for (directory in rootDirectories) {
                if (isMusicDirectory(directory.name) || isIgnoredTh10Subdirectory(directory.name)) continue
                val subId = DocumentsContract.getDocumentId(directory.uri)
                val (subFiles, subDirs) = listChildren(treeUri, subId, ".")
                if (subFiles.any { Th10ImportRules.isAnyContentCandidateName(it.name) }) {
                    val nested = subFiles.toMutableList()
                    for (musicDir in subDirs) {
                        if (!isMusicDirectory(musicDir.name)) continue
                        val musicId = DocumentsContract.getDocumentId(musicDir.uri)
                        nested += listChildren(treeUri, musicId, musicDir.name).first
                    }
                    return nested
                }
            }
        }
        if (gameId == "th11" && rootFiles.none { Th11ImportRules.isAnyContentCandidateName(it.name) }) {
            // Check one wrapper folder deep for archive extractions (e.g.
            // `Touhou 11 - Subterranean Animism/th11.dat`).
            for (directory in rootDirectories) {
                if (isMusicDirectory(directory.name) || isIgnoredTh10Subdirectory(directory.name)) continue
                val subId = DocumentsContract.getDocumentId(directory.uri)
                val (subFiles, subDirs) = listChildren(treeUri, subId, ".")
                if (subFiles.any { Th11ImportRules.isAnyContentCandidateName(it.name) }) {
                    val nested = subFiles.toMutableList()
                    for (musicDir in subDirs) {
                        if (!isMusicDirectory(musicDir.name)) continue
                        val musicId = DocumentsContract.getDocumentId(musicDir.uri)
                        nested += listChildren(treeUri, musicId, musicDir.name).first
                    }
                    return nested
                }
            }
        }
        if (gameId == "th12" && rootFiles.none { Th12ImportRules.isAnyContentCandidateName(it.name) }) {
            // Check one wrapper folder deep for archive extractions (e.g.
            // `Touhou 12 - Undefined Fantastic Object/th12.dat` + `th12.exe`).
            for (directory in rootDirectories) {
                if (isMusicDirectory(directory.name) || isIgnoredTh10Subdirectory(directory.name)) continue
                val subId = DocumentsContract.getDocumentId(directory.uri)
                val (subFiles, subDirs) = listChildren(treeUri, subId, ".")
                if (subFiles.any { Th12ImportRules.isAnyContentCandidateName(it.name) }) {
                    val nested = subFiles.toMutableList()
                    for (musicDir in subDirs) {
                        if (!isMusicDirectory(musicDir.name)) continue
                        val musicId = DocumentsContract.getDocumentId(musicDir.uri)
                        nested += listChildren(treeUri, musicId, musicDir.name).first
                    }
                    return nested
                }
            }
        }
        val entries = rootFiles.toMutableList()
        // Only the music folder is entered; everything else is left alone.
        for (directory in rootDirectories) {
            if (!isMusicDirectory(directory.name)) continue
            val docId = DocumentsContract.getDocumentId(directory.uri)
            entries += listChildren(treeUri, docId, directory.name).first
        }
        return entries
    }

    private fun isIgnoredTh10Subdirectory(name: String): Boolean =
        name.equals("thcrap", ignoreCase = true) ||
            name.equals("replay", ignoreCase = true) ||
            name.equals("snapshot", ignoreCase = true) ||
            name.equals("screenshots", ignoreCase = true)

    /**
     * True for the folder names installs give their music.
     *
     * Both titles are read from `bgm/`: TH06 keeps its tracks there as
     * `th06_NN.wav`, and TH07 keeps `thbgm.fmt` there. A folder that spells it
     * `music/` is read the same way rather than refused.
     */
    private fun isMusicDirectory(name: String): Boolean =
        name.equals("bgm", ignoreCase = true) || name.equals("music", ignoreCase = true)

    /**
     * Immediate children of one document, split into files and directories.
     *
     * Directories are returned so the caller can decide which ones to enter. A
     * subfolder is never treated as a file: opening one as an archive would fail
     * in a way that reads as "your copy is broken".
     */
    private fun listChildren(
        treeUri: Uri,
        parentId: String,
        directory: String
    ): Pair<List<Entry>, List<Entry>> {
        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, parentId)
        val files = mutableListOf<Entry>()
        val directories = mutableListOf<Entry>()
        resolver.query(
            childrenUri,
            arrayOf(
                DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                DocumentsContract.Document.COLUMN_MIME_TYPE
            ),
            null,
            null,
            null
        )?.use { cursor ->
            while (cursor.moveToNext()) {
                // safeName throws on names that would escape the game directory.
                // One such entry must not abort the listing of the whole folder,
                // so it is skipped like any other unusable file.
                val name = runCatching { Th06ImportRules.safeName(cursor.getString(1).orEmpty()) }
                    .getOrNull() ?: continue
                if (name.startsWith(".")) continue
                val id = cursor.getString(0) ?: continue
                val uri = DocumentsContract.buildDocumentUriUsingTree(treeUri, id)
                val entry = Entry(uri, name, directory)
                if (cursor.getString(2) == DocumentsContract.Document.MIME_TYPE_DIR) {
                    directories += entry
                } else {
                    files += entry
                }
            }
        }
        return files to directories
    }

    /**
     * Which of the staged copies are not readable PBG3 archives.
     *
     * Real installs contain files that are not archives at all: a readme, a `.dat`
     * belonging to another game, a truncated copy. Installing one and letting the
     * engine fail later turns into an unexplained exit, so the landed copy is
     * parsed here. This is why the copies are staged first: the check runs on the
     * file that would actually be installed, without copying anything twice.
     */
    private fun verifyArchives(staged: List<Pair<File, File>>): Set<String> {
        val unreadable = mutableSetOf<String>()
        for ((temp, destination) in staged) {
            // Only the six PBG3 role archives are checked. Everything else — the
            // font, the music tracks, the score file — is not a PBG3 archive and
            // would read as "unreadable" if it were tested as one.
            if (Th06ImportRules.roleOf(destination.name) == null) continue
            val entries = runCatching { Pbg3Native.indexEntryNames(temp.absolutePath) }
                .getOrDefault(emptyArray())
            if (entries.isEmpty()) unreadable += destination.name
        }
        return unreadable
    }

    /**
     * Size of a document without reading it.
     *
     * Used only to decide whether an installed copy is already the file being
     * offered. A null means the size is unknown, which makes the caller copy the
     * file: guessing "unchanged" from a name alone could keep a stale archive.
     */
    private fun sizeOf(uri: Uri): Long? = runCatching {
        resolver.query(uri, arrayOf(DocumentsContract.Document.COLUMN_SIZE), null, null, null)
            ?.use { cursor -> if (cursor.moveToFirst() && !cursor.isNull(0)) cursor.getLong(0) else null }
    }.getOrNull()

    private fun discard(staged: List<Pair<File, File>>) {
        staged.forEach { it.first.delete() }
    }

    private fun discardAndReject(staged: List<Pair<File, File>>, reason: String): Outcome {
        discard(staged)
        return Outcome.Rejected(reason)
    }
}
