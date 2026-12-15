package org.touhou.android

import android.content.Context
import android.content.SharedPreferences

/**
 * The one place that answers "may this build produce a diagnostic report?".
 *
 * The settings screen hides the export controls when Developer Mode is off, but that is
 * presentation, not security: [DiagnosticsExport] asks this object again when an export is
 * actually requested, so a stale screen, a recreated activity or a future caller cannot
 * reach the report while the switch is off. Disabling the mode rewrites the preference and
 * the next check sees it — there is no cached copy to invalidate.
 *
 * The gate's storage key is [TouchPreferences.DEVELOPER_MODE], which the settings screen's
 * seven-tap unlock already writes, so both halves of the feature agree on one switch.
 */
internal object DeveloperMode {

    /** The preference that carries the switch. */
    const val KEY: String = TouchPreferences.DEVELOPER_MODE

    /** Read the switch from the launcher's own preferences file. */
    fun isEnabled(context: Context): Boolean = isEnabled(preferences(context))

    /** Read the switch from a preferences handle the caller already has. */
    fun isEnabled(prefs: SharedPreferences): Boolean = prefs.getBoolean(KEY, false)

    /**
     * Turn the switch on or off, and forget the half-counted taps either way.
     *
     * Off is immediate and complete: the tap count resets, so re-enabling takes seven taps
     * again, and the floating monitor is switched off so no overlay outlives the mode that
     * justified it.
     */
    fun setEnabled(context: Context, enabled: Boolean) {
        val prefs = preferences(context)
        prefs.edit()
            .putBoolean(KEY, enabled)
            .putInt(TouchPreferences.DEVELOPER_TAP_COUNT, if (enabled) TouchPreferences.DEVELOPER_MODE_TAPS_REQUIRED else 0)
            .putBoolean(TouchPreferences.DEVELOPER_MONITOR_SHOWN, false)
            .apply()
        if (!enabled) {
            runCatching { SystemMonitorManager.getInstance()?.hide() }
        }
    }

    /**
     * Throw unless the switch is on, re-reading it now.
     *
     * Used by the export path so the restriction lives in the functionality rather than in
     * the screen that calls it. [Disabled] is a [SecurityException] so an uncaught one is
     * unambiguous in a bug report.
     */
    fun requireEnabled(context: Context) {
        if (!isEnabled(context)) {
            throw Disabled()
        }
    }

    /** Raised when something asked for a developer-only feature with the switch off. */
    class Disabled : SecurityException(
        "Diagnostic reports are only available while Developer Mode is enabled."
    )

    private fun preferences(context: Context): SharedPreferences =
        context.getSharedPreferences(TouchPreferences.FILE, Context.MODE_PRIVATE)
}
