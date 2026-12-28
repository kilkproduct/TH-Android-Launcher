package org.touhou.android

/**
 * One failed translation install, shown on the game's install row as
 * "(language) failed to be fetched" plus a diagnostic detail line. Keyed
 * by game id in the UI state; cleared when a new attempt starts or
 * succeeds. A failure is never hidden and never reported as success:
 * the row keeps its Install/Update button so the user can retry.
 */
internal data class TranslationFailure(
    /** Catalogue code that failed, e.g. `lang_pt`. */
    val languageCode: String,
    /** Human-readable cause for the detail line / error log. */
    val detail: String,
)

/**
 * The language codes this launcher can install, and what they are called.
 *
 * The catalogue below is the offline fallback: on a first launch (or with
 * no connection and no cached manifest) the settings screen still lists
 * these names. The language repository manifest
 * ([LanguageRepository.Manifest]) is the authority when it can be fetched
 * or was cached — it says which games each language actually ships a
 * package for, and supplies the SHA-256 every download is verified
 * against. Maintenance rule: the packager script's catalogue mirrors
 * this list, and a contract test pins the two together.
 */
internal object TranslationLanguages {

    /** English, the language Touhou Patch Center always publishes. */
    const val DEFAULT: String = TouchPreferences.TRANSLATION_LANGUAGE_DEFAULT

    /**
     * Languages this build knows by name, in the order they are listed.
     *
     * Verified against the upstream packs on 2026-12-19: exactly these
     * packs are published. `lang_br`/`lang_mx`/`lang_zt` do not exist
     * upstream (404), so they are NOT offered — offering a code nobody
     * publishes made Install fail after the user was promised it. (They
     * keep display names below so a future manifest entry still reads
sensibly.) Portuguese is ONE upstream pack (`lang_pt`, European +
     * Brazilian contributors alike); there is no separate Brazilian pack.
     */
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
     * Discovery is metadata-driven: when the language repository
     * publishes a language this build predates (say `lang_th`), the name
     * comes from the ISO language the code names rather than from a
     * table that would need a release to extend. Codes that are not real
     * ISO languages keep the old behaviour (the uppercased suffix), so
     * identifiers stay recognisable.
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
        "lang_pt" -> "Portuguese patch (single upstream pack for Portugal and Brazil) — downloaded from this launcher's language repository when you install."
        else -> "${displayName(code)} patch — downloaded from this launcher's language repository when you install."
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

    /** Whether [gameId] can display [language] at all (structural rules only). */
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

        /** The repository manifest lists no package for this title. */
        PATCH_DOES_NOT_COVER_TITLE,

        /**
         * The package exists but every entry is a `.jdiff` diff or thcrap
         * script this launcher cannot apply yet — installing would
         * download the package and change nothing on screen.
         */
        PATCH_SCRIPTS_ONLY,
    }

    /**
     * How much of THIS launcher's translation story one manifest package
     * covers for one game, from the package counts the packager derived
     * from upstream's own listing (thcrap scripts and non-appliable diffs
     * count as blocked; appliable dialogue diffs are loadable, since the
     * engines apply them at file load). The `files - verbatim - diff`
     * remainder is the unsupported count under both the current manifest
     * shape and the pre-diff one (where `jdiffExcluded` carried the
     * excluded dialogue diffs instead).
     * Without a manifest (offline, nothing cached) this is
     * [PatchInstallPlan.Coverage.NONE] and availability falls back to the
     * structural rules.
     */
    fun coverage(
        gameId: String,
        language: String,
        manifest: LanguageRepository.Manifest?,
    ): PatchInstallPlan.Coverage {
        val pkg = manifest?.packageFor(language, gameId) ?: return PatchInstallPlan.Coverage.NONE
        val loadable = pkg.verbatim + pkg.diff
        val blocked = pkg.files - pkg.verbatim - pkg.diff + pkg.jdiffExcluded
        return when {
            loadable > 0 && blocked == 0 -> PatchInstallPlan.Coverage.FULL
            loadable > 0 -> PatchInstallPlan.Coverage.PARTIAL
            blocked > 0 -> PatchInstallPlan.Coverage.UNSUPPORTED_ONLY
            else -> PatchInstallPlan.Coverage.NONE
        }
    }

    /**
     * Availability of [language] for [gameId] given the repository
     * manifest. The manifest is the source of truth for which games a
     * language ships: with one in hand, a language is offered only when
     * its package for this title contains loadable files. TH08 keeps its
     * structural rule (English via the native pack compiler, everything
     * else refused) regardless of the manifest — no overlay package is
     * ever built for it. Without a manifest (offline, nothing cached)
     * the structural rules apply and a failed fetch surfaces on the row
     * instead of hiding the language.
     */
    fun availability(
        gameId: String,
        language: String,
        manifest: LanguageRepository.Manifest?,
    ): Availability {
        if (!PatchInstallPlan.supportedFor(gameId)) return Availability.TITLE_TAKES_NO_PATCH
        if (gameId in ENGLISH_ONLY_GAMES) {
            return if (language == DEFAULT) Availability.AVAILABLE else Availability.ENGLISH_ONLY_TITLE
        }
        val pkg = manifest?.packageFor(language, gameId)
        if (manifest != null && pkg == null) return Availability.PATCH_DOES_NOT_COVER_TITLE
        if (pkg != null && pkg.verbatim == 0) return Availability.PATCH_SCRIPTS_ONLY
        return Availability.AVAILABLE
    }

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
