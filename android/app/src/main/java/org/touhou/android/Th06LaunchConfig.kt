package org.touhou.android

/**
 * Storage path conventions for Touhou 6: the Embodiment of Scarlet Devil (`:th06`).
 *
 * The two directories are separate on purpose and must not be confused: `games/th06`
 * holds the imported install (the six PBG3 archives, the font, the music tracks) and
 * is data; `saves/th06` holds everything the game writes -- its config, its score file
 * and its replays -- and is progress. Export and restore only ever touch the second.
 */
internal object Th06LaunchConfig {
    const val DATA_RELATIVE_DIR = "games/th06"
    const val SAVE_RELATIVE_DIR = "saves/th06"
}
