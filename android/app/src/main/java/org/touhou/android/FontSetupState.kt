package org.touhou.android

/**
 * What the first-launch font screen shows, given what is on disk and what the
 * storage search could see.
 *
 * Kept free of Android types so every combination can be tested on the JVM: this
 * is the first screen a player sees, and a wrong answer here either nags someone
 * who has the font or hides the one step that makes Play work.
 */
internal object FontSetupState {

    /** What the screen is for. */
    enum class Screen {
        /**
         * The font is already installed in the app, so there is nothing to ask.
         * The screen is not shown; it exists as a state so the decision is
         * complete rather than implied.
         */
        NOT_NEEDED,

        /** First launch without the font: explain, look, and offer to install. */
        ASK,

        /** Done, and the player should be told before being sent to the library. */
        DONE
    }

    /** The message under the heading, given the latest search result. */
    enum class ScanMessage {
        /** The search never ran, or ran before permission was granted. */
        NOT_LOOKED,

        /** A copy was found on the device, ready to install. */
        FOUND_ON_DEVICE,

        /** Nothing was found, and the search could look everywhere it needed to. */
        NOT_FOUND,

        /**
         * Nothing was found, but the search was not allowed to look — so the font
         * may well be there. Saying "not found" would be a claim the app cannot
         * support.
         */
        NOT_FOUND_LOOKED_PARTIALLY
    }

    /**
     * Whether the first-launch screen is shown.
     *
     * [permanentlyDismissed] means the player chose to continue without the font,
     * so the screen stays away whether or not the font later arrives: showing it
     * again would overrule a decision they already made, and installing it is
     * still possible from a title's page.
     */
    fun screen(fontInstalled: Boolean, permanentlyDismissed: Boolean): Screen = when {
        permanentlyDismissed -> Screen.NOT_NEEDED
        fontInstalled -> Screen.NOT_NEEDED
        else -> Screen.ASK
    }

    /**
     * The message for a finished search.
     *
     * [searchFinished] is false before any search has completed. A found copy is
     * always reported as found, because that is the one result that lets the
     * player finish in one tap; only a miss has to be qualified by how much of the
     * device the search could see.
     */
    fun message(searchFinished: Boolean, found: Boolean, searchedSharedStorage: Boolean): ScanMessage = when {
        !searchFinished -> ScanMessage.NOT_LOOKED
        found -> ScanMessage.FOUND_ON_DEVICE
        searchedSharedStorage -> ScanMessage.NOT_FOUND
        else -> ScanMessage.NOT_FOUND_LOOKED_PARTIALLY
    }

    /**
     * Whether the screen should offer the storage permission.
     *
     * Only when the permission exists and is not already granted: on Android 13
     * and later there is no permission that would widen the search, so a dialog
     * there would ask for something and then change nothing.
     */
    fun shouldRequestPermission(permission: String?, granted: Boolean): Boolean =
        permission != null && !granted

    /** How the install button reads for the current message. */
    fun installLabel(message: ScanMessage): String = when (message) {
        ScanMessage.FOUND_ON_DEVICE -> "Install the copy found on this device"
        else -> "Choose ${FontStore.FILE_NAME}"
    }
}
