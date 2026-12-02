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

    /**
     * What the screen should offer, now that a font ships with the app.
     *
     * The screen used to be the only way to get a font, so it had to be shown on
     * every first launch. It is now about *replacing* the bundled font, which is a
     * preference rather than a requirement: the bundled one draws every character
     * the games use, and MS Gothic only looks more like the original.
     */
    enum class Offer {
        /** Nothing to ask: a font works, and the bundled one is as good as it gets. */
        NONE,

        /**
         * A font works but the player may prefer the original: offer to install MS
         * Gothic. Shown from a title's page, never as a first screen.
         */
        OPTIONAL,

        /** Nothing usable is installed and the app cannot supply one. Must be fixed. */
        REQUIRED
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
     * What to offer, given whether a font works for a title and whether the app
     * ships one.
     *
     * [fontWorks] means the title has a font it can open, from any source — the
     * bundled one, a font the player installed, or MS Gothic they copied across.
     * [bundledAvailable] means the APK contains one and could therefore always
     * supply it.
     *
     * With a bundled font the requirement disappears: the app cannot ship MS
     * Gothic, and shipping *a* font means a game never stops for want of one. What
     * remains is a genuine preference, so it is offered rather than demanded, and
     * never as the first screen a new player sees.
     */
    fun offer(fontWorks: Boolean, bundledAvailable: Boolean): Offer = when {
        fontWorks -> Offer.OPTIONAL
        bundledAvailable -> Offer.NONE
        else -> Offer.REQUIRED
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
