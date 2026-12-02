package org.touhou.android

/**
 * The on-screen control preferences, and the names they are stored under.
 *
 * Kept in one place because two activities and one Compose screen read them: the
 * launcher writes the setting, and the game activity reads it when it builds the
 * board. A literal repeated in three files is a literal that eventually disagrees
 * with itself, which here would mean a setting that looks saved and never applies.
 */
internal object TouchPreferences {
    /** The preferences file the launcher already owns. */
    const val FILE = "launcher_preferences"

    /** Which side the buttons go on. */
    const val HANDEDNESS = "touch_handedness"

    /** The value of [HANDEDNESS] for a left-handed player. */
    const val LEFT = "left"

    /** The value of [HANDEDNESS] for a right-handed player. */
    const val RIGHT = "right"

    /**
     * True when the stored value means left-handed.
     *
     * Left is *both* an explicit choice and what an absent one means, because left is
     * what this app ships with: a player who has never opened the setting gets the
     * buttons on the left. Only a stored "right" moves them, so the setting still
     * works for anyone who flips it.
     */
    fun isLeftHanded(storedValue: String?): Boolean = storedValue != RIGHT

    /** What to store for a choice. */
    fun valueFor(leftHanded: Boolean): String = if (leftHanded) LEFT else RIGHT
}
