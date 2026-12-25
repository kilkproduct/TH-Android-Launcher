package org.touhou.android

/**
 * The thcrap language codes the launcher can install, and what they are called.
 *
 * Two surfaces need this: the settings screen shows the names, and the install path
 * writes progress messages. They used to disagree, because the settings screen had
 * its own private copy and the install path printed the raw code ("lang_es patch
 * installed"), which reads like an error rather than a language.
 */
internal object TranslationLanguages {

    /** English, the language Touhou Patch Center always publishes. */
    const val DEFAULT: String = TouchPreferences.TRANSLATION_LANGUAGE_DEFAULT

    /**
     * Languages this build knows by name, in the order they are listed.
     *
     * The screen used to show nothing at all until a server query came back, so a
     * slow or blocked connection left the setting with no options to choose from.
     * These are offered up front; discovery adds anything newer on top, and
     * installing a language the server has dropped fails with a message that says
     * so rather than silently doing nothing.
     */
    // Verified against srv.thpatch.net/<code>/patch.js on 2026-12-19:
    // exactly these packs are published. lang_br/lang_mx/lang_zt 404 there
    // (probed as extra candidates instead — offering a code the server has
    // never published made Install fail after the user was promised it).
    // Portuguese is ONE upstream pack (lang_pt, European + Brazilian
    // contributors alike); there is no separate Brazilian pack to offer.
    val catalogue: List<String> = listOf(
        "lang_en",
        "lang_es",
        "lang_fr",
        "lang_de",
        "lang_it",
        "lang_pt",
        "lang_nl",
        "lang_pl",
        "lang_ru",
        "lang_uk",
        "lang_zh",
        "lang_ja",
        "lang_ko",
        "lang_vi",
        "lang_id",
        "lang_hu",
    )

    /** Human-readable name for a thcrap language code (e.g. "lang_en" -> "English"). */
    fun displayName(code: String): String = when (code) {
        "lang_en" -> "English"
        "lang_es" -> "Spanish"
        "lang_fr" -> "French"
        "lang_de" -> "German"
        "lang_it" -> "Italian"
        "lang_zh" -> "Chinese (Simplified)"
        "lang_zt" -> "Chinese (Traditional)"
        "lang_ru" -> "Russian"
        "lang_ko" -> "Korean"
        "lang_pl" -> "Polish"
        "lang_pt" -> "Portuguese"
        "lang_nl" -> "Dutch"
        "lang_ja" -> "Japanese"
        "lang_uk" -> "Ukrainian"
        "lang_vi" -> "Vietnamese"
        "lang_hm" -> "Hindi"
        "lang_hu" -> "Hungarian"
        "lang_id" -> "Indonesian"
        "lang_mx" -> "Spanish (Latin America)"
        "lang_br" -> "Portuguese (Brazil)"
        else -> readableNameForUnknownCode(code)
    }

    /**
     * Names a code this build has no row for, from the code itself.
     *
     * Discovery is metadata-driven: when Touhou Patch Center publishes a
     * language this build predates (say `lang_th`), the name comes from the
     * ISO language the code names rather than from a table that would need a
     * release to extend. Codes that are not real ISO languages keep the old
     * behaviour (the uppercased suffix), so identifiers stay recognisable.
     */
    private fun readableNameForUnknownCode(code: String): String {
        val tag = code.removePrefix("lang_")
        val languageTag = when (tag) {
            "zt" -> "zh-TW"
            "zh" -> "zh-CN"
            else -> tag
        }
        val language = languageTag.substringBefore('-')
        if (language.lowercase() !in java.util.Locale.getISOLanguages().map { it.lowercase() }.toSet()) {
            return tag.uppercase()
        }
        val display = java.util.Locale.forLanguageTag(languageTag)
            .getDisplayLanguage(java.util.Locale.ENGLISH)
        return display.replaceFirstChar { it.uppercase() }.ifBlank { tag.uppercase() }
    }

    /** Short description shown under the selected language. */
    fun description(code: String): String = when (code) {
        DEFAULT -> "Default language patch from Touhou Patch Center."
        // One upstream pack serves both European and Brazilian readers;
        // saying so stops a second, nonexistent "Brazilian" entry looking
        // like the missing piece.
        "lang_pt" -> "Portuguese patch (single upstream pack for Portugal and Brazil) — downloaded from Touhou Patch Center when you install."
        else -> "${displayName(code)} patch — downloaded from Touhou Patch Center when you install."
    }

    /**
     * Titles whose translation is the engine's own compiled English pack rather
     * than an overlay of loose files.
     *
     * TH08's port compiles `th08-thcrap` into `libth08.so` and has no overlay
     * reader, so a downloaded Spanish pack would land in `th08/thpatch/` and never
     * be loaded — an install button that downloads a hundred files and changes no
     * text on screen. English is the one language it can actually show.
     */
    private val ENGLISH_ONLY_GAMES = setOf("th08")

    /** Whether [gameId] can display [language] at all. */
    fun supportsLanguage(gameId: String, language: String): Boolean =
        PatchInstallPlan.supportedFor(gameId) &&
            (gameId !in ENGLISH_ONLY_GAMES || language == DEFAULT)

    /** Why a language can or cannot be used for a title, for the settings UI. */
    enum class Availability {
        /** The patch (or the built-in pack) can be installed for this title. */
        AVAILABLE,

        /** This title takes no thcrap overlay patch at all. */
        TITLE_TAKES_NO_PATCH,

        /** This title only ever shows its compiled-in English pack. */
        ENGLISH_ONLY_TITLE,

        /** The patch's own manifest does not list this title. */
        PATCH_DOES_NOT_COVER_TITLE,

        /**
         * The patch lists files for this title, but every one of them is a
         * `.jdiff` diff or thcrap script this launcher cannot apply yet —
         * installing would download the pack and change nothing on screen.
         */
        PATCH_SCRIPTS_ONLY,
    }

    /**
     * How much of [language]'s patch this launcher can apply for
     * [gameId], from the server's `files.js` listing when discovery
     * fetched one. Upstream manifests publish no `games` list, so the
     * listing's per-game prefixes are the source of truth (see
     * [PatchInstallPlan.coverage]); without a listing this is
     * [PatchInstallPlan.Coverage.NONE] and availability falls back to the
     * structural rules.
     */
    fun coverage(
        gameId: String,
        language: String,
        discovered: Map<String, ThcrapPatch>,
    ): PatchInstallPlan.Coverage {
        val patch = discovered[language] ?: return PatchInstallPlan.Coverage.NONE
        return PatchInstallPlan.coverage(gameId, patch)
    }

    /**
     * Short coverage note for the settings UI, or null when there is
     * nothing to warn about. A PARTIAL pack still installs (its images and
     * converted texts load), but the user is told up front that dialogue
     * stays untranslated until `.jdiff` support lands — never after the
     * fact, and never under a "complete" banner.
     */
    fun coverageNote(
        gameId: String,
        language: String,
        discovered: Map<String, ThcrapPatch>,
    ): String? = when (coverage(gameId, language, discovered)) {
        PatchInstallPlan.Coverage.FULL -> "Complete patch for this title."
        PatchInstallPlan.Coverage.PARTIAL ->
            "Partial patch: menus and images install now; dialogue diffs cannot be applied by this launcher yet."
        PatchInstallPlan.Coverage.UNSUPPORTED_ONLY ->
            "This patch is dialogue/scripts only, which this launcher cannot apply yet."
        PatchInstallPlan.Coverage.NONE -> null
        else -> null
    }

    /**
     * Availability of [language] for [gameId] given discovered patch
     * metadata. The server's `files.js` listing is the source of truth:
     * when one was fetched, a language is offered only when it actually
     * ships loadable files for this title (a repository existing says
     * nothing about which games its patch covers — and upstream manifests
     * publish no `games` list to ask instead). The manifest `games` rule
     * still applies when a manifest declares one. No metadata (offline,
     * or discovery has not run) falls back to the structural rules only.
     */
    fun availability(
        gameId: String,
        language: String,
        discovered: Map<String, ThcrapPatch>,
    ): Availability {
        if (!PatchInstallPlan.supportedFor(gameId)) return Availability.TITLE_TAKES_NO_PATCH
        if (gameId in ENGLISH_ONLY_GAMES && language != DEFAULT) {
            return Availability.ENGLISH_ONLY_TITLE
        }
        val patch = discovered[language]
        if (patch != null && patch.games.isNotEmpty() && !patch.supports(gameId)) {
            return Availability.PATCH_DOES_NOT_COVER_TITLE
        }
        if (patch?.files != null) {
            return when (PatchInstallPlan.coverage(gameId, patch)) {
                PatchInstallPlan.Coverage.FULL,
                PatchInstallPlan.Coverage.PARTIAL -> Availability.AVAILABLE
                PatchInstallPlan.Coverage.UNSUPPORTED_ONLY -> Availability.PATCH_SCRIPTS_ONLY
                PatchInstallPlan.Coverage.NONE -> Availability.PATCH_DOES_NOT_COVER_TITLE
                else -> Availability.AVAILABLE
            }
        }
        return Availability.AVAILABLE
    }

    /** Whether [gameId] can display [language], honouring discovered metadata. */
    fun supportsLanguage(
        gameId: String,
        language: String,
        discovered: Map<String, ThcrapPatch>,
    ): Boolean = availability(gameId, language, discovered) == Availability.AVAILABLE

    /**
     * The imported games that can take [language], in catalog order.
     *
     * A translation overlays one game's files, so the list has to be per game: the
     * settings screen used to offer one Install button and no game to install for,
     * which is why pressing it never installed anything.
     */
    fun installableGames(
        titles: List<TitleMeta>,
        installed: Map<String, Boolean>,
        language: String = DEFAULT,
    ): List<TitleMeta> = titles.filter { title ->
        installed[title.id] == true && supportsLanguage(title.id, language)
    }
}
