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
    val catalogue: List<String> = listOf(
        "lang_en",
        "lang_es",
        "lang_fr",
        "lang_de",
        "lang_it",
        "lang_pt",
        "lang_br",
        "lang_mx",
        "lang_nl",
        "lang_pl",
        "lang_ru",
        "lang_uk",
        "lang_zh",
        "lang_zt",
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
        else -> code.removePrefix("lang_").uppercase()
    }

    /** Short description shown under the selected language. */
    fun description(code: String): String = when (code) {
        DEFAULT -> "Default language patch from Touhou Patch Center."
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
