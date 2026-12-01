package org.touhou.android

/**
 * What the launcher asks the player to select, and in what order.
 *
 * Kept free of Android types so the sequence can be unit-tested on the JVM: the
 * rules themselves are the thing most likely to be wrong (asking for music
 * before the game, re-asking for something already installed, treating a partial
 * selection as an error).
 */
internal object ImportSteps {

    const val STEP_ARCHIVES = "archives"
    const val STEP_MUSIC = "music"
    const val STEP_FONT = "font"

    /** One thing the launcher asks the player to select. */
    data class Step(
        /** Stable key, persisted so a rotation does not lose the step. */
        val key: String,
        /** Shown to the player above the picker. */
        val prompt: String,
        /** True when the step accepts several files in one selection. */
        val multiple: Boolean
    )

    /**
     * Steps still outstanding for a title, given what is already installed.
     * A completed step is never asked for again, so an interrupted import resumes
     * instead of restarting, and re-running it fills only the gaps.
     */
    fun pending(gameId: String, installed: List<String>): List<Step> = when (gameId) {
        "th06" -> buildList {
            val missing = Th06ImportRules.missingRoles(installed)
            if (missing.isNotEmpty()) {
                add(
                    Step(
                        STEP_ARCHIVES,
                        "Select your game's archive files. Still needed: ${missing.joinToString(", ")}. " +
                            "You can select several at once, or one at a time.",
                        multiple = true
                    )
                )
            }
            if (installed.none { Th06ImportRules.isMusicArchive(it) }) {
                add(
                    Step(
                        STEP_MUSIC,
                        "Select thbgm.dat for the background music. It ships beside the game " +
                            "executable, not inside the archives.",
                        multiple = false
                    )
                )
            }
        }
        "th07" -> when {
            installed.none { Th07ImportRules.matchingName(installed, Th07ImportRules.gameFile) != null } ->
                listOf(
                    Step(
                        STEP_ARCHIVES,
                        "Select th07.dat. You can include the font file in the same selection.",
                        multiple = true
                    )
                )
            installed.none { Th07ImportRules.matchingName(installed, Th07ImportRules.fontFile) != null } ->
                listOf(
                    Step(
                        STEP_FONT,
                        "Select ${Th07ImportRules.fontFile}, the MS Gothic font the engine needs for " +
                            "menu text. It is in your Windows fonts folder.",
                        multiple = false
                    )
                )
            installed.none { Th07ImportRules.isMusicFile(it) } ->
                listOf(
                    Step(
                        STEP_MUSIC,
                        "Select ${Th07ImportRules.musicFile} for the background music.",
                        multiple = false
                    )
                )
            else -> emptyList()
        }
        else -> emptyList()
    }

    /**
     * Whether the title can start with exactly these files.
     *
     * TH06 needs its six archives; TH07 needs th07.dat and its font. Music is
     * deliberately not required — the engine runs silently without it — because
     * blocking a launch on a file the player has not found yet is the kind of
     * over-strict import this replaces.
     */
    fun launchProblem(gameId: String, installed: List<String>): String? = when (gameId) {
        "th06" -> {
            val missing = Th06ImportRules.missingRoles(installed)
            if (missing.isEmpty()) null else "Still needed: ${missing.map { "$it archive" }.joinToString(", ")}."
        }
        "th07" -> {
            val missing = listOf(Th07ImportRules.gameFile, Th07ImportRules.fontFile)
                .filter { required -> Th07ImportRules.matchingName(installed, required) == null }
            if (missing.isNotEmpty()) "Still needed: ${missing.joinToString(", ")}." else null
        }
        else -> null
    }

    /**
     * The single slot a file fills. One file per slot keeps an install
     * unambiguous, which is what the engine's name resolution relies on.
     * `null` means this title has no use for the file.
     */
    fun slotFor(gameId: String, name: String): String? {
        val music = if (gameId == "th06") Th06ImportRules.isMusicArchive(name) else Th07ImportRules.isMusicFile(name)
        if (music) return STEP_MUSIC
        if (gameId == "th06") return Th06ImportRules.roleOf(name)
        return when {
            Th07ImportRules.matchingName(listOf(name), Th07ImportRules.gameFile) != null -> "game"
            Th07ImportRules.matchingName(listOf(name), Th07ImportRules.fontFile) != null -> STEP_FONT
            else -> null
        }
    }
}
