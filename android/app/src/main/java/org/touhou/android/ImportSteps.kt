package org.touhou.android

/**
 * The role each installed file fills, and whether a title can start.
 *
 * Kept free of Android types so the rules can be unit-tested on the JVM. This is
 * what the folder picker and the launcher's installed-check share: the folder
 * import decides what to copy, and [GameRegistry] decides whether what is there
 * is enough to launch.
 */
internal object ImportSteps {

    const val STEP_ARCHIVES = "archives"
    const val STEP_MUSIC = "music"
    const val STEP_FONT = "font"

    /**
     * Whether the title can start with exactly these files.
     *
     * TH06 needs its six archives; TH07 needs th07.dat. Music is deliberately not
     * required — the engine runs silently without it — because blocking a launch
     * on a file the player has not found yet is the kind of over-strict import
     * this replaces. The font is not required either: the app supplies one.
     */
    fun launchProblem(gameId: String, installed: List<String>): String? = when (gameId) {
        "th06" -> {
            val missing = Th06ImportRules.missingRoles(installed)
            if (missing.isEmpty()) null else "Still needed: ${missing.map { "$it archive" }.joinToString(", ")}."
        }
        "th07" -> {
            // The font is not in this list on purpose: the app writes its own copy
            // before the engine starts, so a missing font is never a reason a game
            // cannot launch.
            val missing = listOf(Th07ImportRules.gameFile)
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
        // TH06's music is a set of track files, TH07's is one archive; in both
        // cases it fills one optional slot and never blocks a launch.
        val music = if (gameId == "th06") Th06ImportRules.isMusicFile(name) else Th07ImportRules.isMusicAsset(name)
        if (music) return STEP_MUSIC
        if (gameId == "th06") return Th06ImportRules.roleOf(name)
        return when {
            Th07ImportRules.matchingName(listOf(name), Th07ImportRules.gameFile) != null -> "game"
            Th07ImportRules.matchingName(listOf(name), Th07ImportRules.fontFile) != null -> STEP_FONT
            else -> null
        }
    }
}
