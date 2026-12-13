package org.touhou.android

/**
 * The on-screen control and runtime preferences, and the names they are stored under.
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
    @JvmStatic
    fun isLeftHanded(storedValue: String?): Boolean = storedValue != RIGHT

    /** What to store for a choice. */
    @JvmStatic
    fun valueFor(leftHanded: Boolean): String = if (leftHanded) LEFT else RIGHT

    // ── Issue #20: touch control options ──────────────────────────────────

    /** Button size as a fraction of the default (1.0 = default, larger = bigger buttons). */
    const val BUTTON_SIZE = "touch_button_size"

    /** Button opacity as a fraction (0.1 = faint, 1.0 = solid). */
    const val BUTTON_OPACITY = "touch_button_opacity"

    /** Joystick dead zone as a fraction of screen height (smaller = more sensitive). */
    const val JOYSTICK_DEAD_ZONE = "touch_joystick_dead_zone"

    /** Default button size fraction. */
    const val BUTTON_SIZE_DEFAULT = "1.0"

    /** Default button opacity fraction. */
    const val BUTTON_OPACITY_DEFAULT = "0.85"

    /** Default joystick dead zone fraction of height. */
    const val JOYSTICK_DEAD_ZONE_DEFAULT = "0.06"

    /**
     * Per-button adjustments made in the layout editor, as [TouchLayout] stores them.
     *
     * Empty means "the default layout", which is what almost every player has: the
     * editor only writes a button once it has been moved, resized, faded or hidden.
     */
    const val TOUCH_LAYOUT = "touch_layout"

    /** Reads the stored layout; a missing or unreadable value is the default layout. */
    @JvmStatic
    fun touchLayout(prefs: android.content.SharedPreferences): TouchLayout =
        TouchLayout.parse(prefs.getString(TOUCH_LAYOUT, null))

    /** Stores a layout; the default one is stored as an empty string. */
    @JvmStatic
    fun writeTouchLayout(prefs: android.content.SharedPreferences, layout: TouchLayout) {
        prefs.edit().putString(TOUCH_LAYOUT, layout.serialize()).apply()
    }

    /** Returns the stored button size, or the default when unset. */
    @JvmStatic
    fun buttonSize(prefs: android.content.SharedPreferences): Float =
        prefs.getString(BUTTON_SIZE, BUTTON_SIZE_DEFAULT)?.toFloatOrNull()?.coerceIn(0.5f, 2.0f) ?: 1.0f

    /** Returns the stored button opacity, or the default when unset. */
    @JvmStatic
    fun buttonOpacity(prefs: android.content.SharedPreferences): Float =
        prefs.getString(BUTTON_OPACITY, BUTTON_OPACITY_DEFAULT)?.toFloatOrNull()?.coerceIn(0.1f, 1.0f) ?: 0.85f

    /** Returns the stored joystick dead zone, or the default when unset. */
    @JvmStatic
    fun joystickDeadZone(prefs: android.content.SharedPreferences): Float =
        prefs.getString(JOYSTICK_DEAD_ZONE, JOYSTICK_DEAD_ZONE_DEFAULT)?.toFloatOrNull()?.coerceIn(0.02f, 0.15f) ?: 0.06f

    // ── Issue #16: translation language ───────────────────────────────────

    /** Which language patch to install from Touhou Patch Center (e.g. "lang_en", "lang_es"). */
    const val TRANSLATION_LANGUAGE = "translation_language"

    /** The default (English) language code. */
    const val TRANSLATION_LANGUAGE_DEFAULT = "lang_en"

    /** Returns the stored translation language, or English when unset. */
    @JvmStatic
    fun translationLanguage(prefs: android.content.SharedPreferences): String =
        prefs.getString(TRANSLATION_LANGUAGE, TRANSLATION_LANGUAGE_DEFAULT) ?: TRANSLATION_LANGUAGE_DEFAULT

    // ── Issue #17: GPU / power mode ───────────────────────────────────────

    /** GPU rendering mode: "performance", "balanced", or "power_saver". */
    const val GPU_MODE = "gpu_mode"

    /** Full performance: no frame-rate or resolution limits. */
    const val GPU_MODE_PERFORMANCE = "performance"

    /** Balanced: modest limits to reduce heat and battery use. */
    const val GPU_MODE_BALANCED = "balanced"

    /** Power saver: aggressive limits to reduce overheating and battery drain. */
    const val GPU_MODE_POWER_SAVER = "power_saver"

    /** Returns the stored GPU mode, or performance when unset. */
    @JvmStatic
    fun gpuMode(prefs: android.content.SharedPreferences): String =
        prefs.getString(GPU_MODE, GPU_MODE_PERFORMANCE)?.let { when (it) {
            GPU_MODE_BALANCED, GPU_MODE_POWER_SAVER -> it
            else -> GPU_MODE_PERFORMANCE
        } } ?: GPU_MODE_PERFORMANCE

    // ── Issue #22: TH07.5 control method ───────────────────────────────

    /** Which movement scheme the on-screen board uses for TH07.5. */
    const val CONTROL_METHOD = "touch_control_method"

    /** Regular analog-stick movement: drag anywhere to steer in 360 degrees. */
    const val CONTROL_METHOD_REGULAR = "regular"

    /** Arrow-key movement: four directional buttons move forward/left/right/backward. */
    const val CONTROL_METHOD_ARROW_KEYS = "arrow_keys"

    /**
     * Integrated d-pad movement: one square under the thumb that reports the direction
     * the thumb sits in, like a touch keyboard's pad.
     */
    const val CONTROL_METHOD_DPAD = "dpad"

    /** Default control method. */
    const val CONTROL_METHOD_DEFAULT = CONTROL_METHOD_REGULAR

    /** Returns the stored control method, or regular when unset. */
    @JvmStatic
    fun controlMethod(prefs: android.content.SharedPreferences): String =
        prefs.getString(CONTROL_METHOD, CONTROL_METHOD_DEFAULT)?.let { when (it) {
            CONTROL_METHOD_ARROW_KEYS -> it
            CONTROL_METHOD_DPAD -> it
            else -> CONTROL_METHOD_REGULAR
        } } ?: CONTROL_METHOD_REGULAR

    // ── Which side the arrow-key pad sits on ─────────────────────────────

    /**
     * The side the arrow-key pad hugs, for the board that shows one.
     *
     * The pad is a movement control, so which thumb has it is a preference of its own:
     * the buttons are where a thumb rests, and the pad goes where the other one does.
     * An unset value means "the side the buttons are not on", which is what a player
     * who has never opened the setting expects.
     */
    const val ARROW_PAD_SIDE = "touch_arrow_pad_side"

    /**
     * The stored side, or null for the automatic one.
     *
     * Anything unrecognised means automatic rather than a guess: a value written by a
     * build with a different word must not decide which thumb moves the player.
     */
    @JvmStatic
    fun arrowPadSideOf(storedValue: String?): TouchBoard.Handedness? = when (storedValue) {
        LEFT -> TouchBoard.Handedness.LEFT
        RIGHT -> TouchBoard.Handedness.RIGHT
        else -> null
    }

    /** What to store for [side]; null clears the choice and follows the buttons. */
    @JvmStatic
    fun arrowPadSideValue(side: TouchBoard.Handedness?): String? = when {
        side == TouchBoard.Handedness.LEFT -> LEFT
        side == TouchBoard.Handedness.RIGHT -> RIGHT
        else -> null
    }

    /** The stored pad side, or null for the automatic one. */
    @JvmStatic
    fun arrowPadSide(prefs: android.content.SharedPreferences): TouchBoard.Handedness? =
        arrowPadSideOf(prefs.getString(ARROW_PAD_SIDE, null))

    // ── Developer mode ──────────────────────────────────────────────────

    /** Whether developer mode has been unlocked (tap version text 7 times). */
    const val DEVELOPER_MODE = "developer_mode"

    /** Number of times the version text has been tapped toward unlocking. */
    const val DEVELOPER_TAP_COUNT = "developer_tap_count"

    /** Number of taps required to unlock developer mode. */
    const val DEVELOPER_MODE_TAPS_REQUIRED = 7

    /** Whether the floating system monitor overlay is currently shown. */
    const val DEVELOPER_MONITOR_SHOWN = "developer_monitor_shown"

    /** Returns true when developer mode is unlocked. */
    @JvmStatic
    fun isDeveloperMode(prefs: android.content.SharedPreferences): Boolean =
        prefs.getBoolean(DEVELOPER_MODE, false)

    /** Returns the current tap count. */
    @JvmStatic
    fun developerTapCount(prefs: android.content.SharedPreferences): Int =
        prefs.getInt(DEVELOPER_TAP_COUNT, 0)

    /** Returns true when the floating monitor is set to be shown. */
    @JvmStatic
    fun developerMonitorShown(prefs: android.content.SharedPreferences): Boolean =
        prefs.getBoolean(DEVELOPER_MONITOR_SHOWN, false)

    /** Window offset of the floating monitor, and how big it was left. */
    const val DEVELOPER_MONITOR_X = "developer_monitor_x"
    const val DEVELOPER_MONITOR_Y = "developer_monitor_y"
    const val DEVELOPER_MONITOR_SCALE = "developer_monitor_scale"

    /** Where the monitor was dragged to, or the default corner. */
    @JvmStatic
    fun developerMonitorX(prefs: android.content.SharedPreferences): Int =
        prefs.getInt(DEVELOPER_MONITOR_X, SystemMonitorLayout.DEFAULT_X)

    @JvmStatic
    fun developerMonitorY(prefs: android.content.SharedPreferences): Int =
        prefs.getInt(DEVELOPER_MONITOR_Y, SystemMonitorLayout.DEFAULT_Y)

    /** The size the monitor was last pinched to, clamped to the usable range. */
    @JvmStatic
    fun developerMonitorScale(prefs: android.content.SharedPreferences): Float =
        SystemMonitorLayout.clampScale(
            prefs.getFloat(DEVELOPER_MONITOR_SCALE, SystemMonitorLayout.DEFAULT_SCALE),
        )
}
