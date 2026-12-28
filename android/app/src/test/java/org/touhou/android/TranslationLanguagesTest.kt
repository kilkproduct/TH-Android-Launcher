package org.touhou.android

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The language a player picks, and the games a patch can actually be installed into.
 *
 * The bug behind these tests was not a wrong name: the settings screen offered a
 * single "Install translation" button and passed the *language code* to a function
 * that expected a *game id*, so every press was refused as an unsupported title and
 * nothing was downloaded. A list of real targets is what makes an install possible.
 */
class TranslationLanguagesTest {

    private val installedHalf = mapOf(
        "th06" to true,
        "th07" to false,
        "th075" to true,
        "th08" to true,
        "th09" to false,
    )

    @Test
    fun `known codes read as languages`() {
        assertEquals("English", TranslationLanguages.displayName("lang_en"))
        assertEquals("Spanish", TranslationLanguages.displayName("lang_es"))
        assertEquals("Chinese (Simplified)", TranslationLanguages.displayName("lang_zh"))
    }

    @Test
    fun `an unknown code degrades to something readable`() {
        // The server can publish a language this build has never heard of, and the
        // screen still has to show it rather than an empty row. The fallback is the
        // code with its prefix stripped, in capitals, so it never reads as a name
        // this build claims to know.
        assertEquals("KLINGON", TranslationLanguages.displayName("lang_klingon"))
        assertEquals("XX", TranslationLanguages.displayName("xx"))
    }

    @Test
    fun `the description names the language that will be downloaded`() {
        assertTrue(TranslationLanguages.description("lang_en").contains("Default"))
        assertTrue(TranslationLanguages.description("lang_fr").contains("French"))
    }

    @Test
    fun `only imported games that take a patch are offered`() {
        val targets = TranslationLanguages.installableGames(TitleCatalog.all, installedHalf).map { it.id }

        // th07 is not imported, so it is not offered even though it supports patches.
        assertTrue("th07 must not be offered when it is not imported", "th07" !in targets)
        // th075 is imported but no patch exists for it, so it is not offered either.
        assertTrue("th075 must not be offered when no patch exists", "th075" !in targets)
        assertEquals(listOf("th06", "th08"), targets)
    }

    @Test
    fun `the offer list keeps the catalogue order`() {
        val everything = TitleCatalog.all.associate { it.id to true }
        val ids = TranslationLanguages.installableGames(TitleCatalog.all, everything).map { it.id }
        assertEquals(ids.sortedBy { id -> TitleCatalog.all.indexOfFirst { it.id == id } }, ids)
        // 15-title catalogue (TH18 removed, TH09.5 hidden for now) minus th075, which takes no patch.
        assertTrue("every supported title is offered when installed", ids.size >= 14)
    }

    @Test
    fun `th08 is offered only for english`() {
        // TH08's port compiles its English pack into the engine and has no overlay
        // reader, so a Spanish download would never be drawn on screen.
        assertTrue(TranslationLanguages.supportsLanguage("th08", TranslationLanguages.DEFAULT))
        assertTrue(!TranslationLanguages.supportsLanguage("th08", "lang_es"))
        assertTrue(TranslationLanguages.supportsLanguage("th06", "lang_es"))
        assertTrue(!TranslationLanguages.supportsLanguage("th075", "lang_en"))
    }

    @Test
    fun `the offer list follows the chosen language`() {
        val installed = TitleCatalog.all.associate { it.id to true }
        val english = TranslationLanguages.installableGames(TitleCatalog.all, installed).map { it.id }
        val spanish = TranslationLanguages
            .installableGames(TitleCatalog.all, installed, "lang_es")
            .map { it.id }

        assertTrue("th08 is an English-only title", "th08" in english)
        assertTrue("th08 must not be offered Spanish", "th08" !in spanish)
        assertEquals(english.filter { it != "th08" }, spanish)
    }

    @Test
    fun `nothing imported means nothing to install`() {
        val nothing = TitleCatalog.all.associate { it.id to false }
        assertTrue(TranslationLanguages.installableGames(TitleCatalog.all, nothing).isEmpty())
    }

    private fun pkgJson(verbatim: Int, unsupported: Int, diff: Int = 0, jdiff: Int = 0): String {
        val files = verbatim + unsupported + diff
        return "{\"file\":\"lang_pt-thX.zip\",\"sha256\":\"" + "a".repeat(64) +
            "\",\"sizeBytes\":100,\"patches\":[\"lang_pt\"]," +
            "\"files\":$files,\"verbatim\":$verbatim,\"diff\":$diff,\"unsupported\":$unsupported," +
            "\"jdiffExcluded\":$jdiff}"
    }

    private fun manifestWithPtPackages(): LanguageRepository.Manifest {
        // Mirrors the verified upstream shape for lang_pt: TH06 partial (one
        // script blocked), TH14 full (images + appliable dialogue diffs),
        // TH20 scripts only, TH19 nothing.
        val games = listOf(
            "\"th06\": ${pkgJson(verbatim = 20, unsupported = 1, diff = 6)}",
            "\"th14\": ${pkgJson(verbatim = 30, unsupported = 0, diff = 28)}",
            "\"th20\": ${pkgJson(verbatim = 0, unsupported = 3, diff = 0)}",
        ).joinToString(",")
        val text = "{\"schema\":1,\"languages\":[{\"code\":\"lang_pt\"," +
            "\"shortCode\":\"pt\",\"name\":\"Portuguese\",\"patch\":\"lang_pt\"," +
            "\"games\":{$games}}]}"
        return LanguageRepository.parse(text)
            ?: error("fixture manifest must parse: $text")
    }

    @Test
    fun `availability follows the repository manifest`() {
        val manifest = manifestWithPtPackages()
        // lang_pt lists no TH19 package: unavailable, not a guess.
        assertEquals(
            TranslationLanguages.Availability.PATCH_DOES_NOT_COVER_TITLE,
            TranslationLanguages.availability("th19", "lang_pt", manifest)
        )
        // lang_pt for TH20 is scripts only: cannot be installed here.
        assertEquals(
            TranslationLanguages.Availability.PATCH_SCRIPTS_ONLY,
            TranslationLanguages.availability("th20", "lang_pt", manifest)
        )
        assertEquals(
            PatchInstallPlan.Coverage.UNSUPPORTED_ONLY,
            TranslationLanguages.coverage("th20", "lang_pt", manifest)
        )
        // lang_pt for TH14 is full (images + appliable dialogue diffs).
        assertEquals(
            TranslationLanguages.Availability.AVAILABLE,
            TranslationLanguages.availability("th14", "lang_pt", manifest)
        )
        assertEquals(
            PatchInstallPlan.Coverage.FULL,
            TranslationLanguages.coverage("th14", "lang_pt", manifest)
        )
        // TH06 still has one blocked script entry.
        assertEquals(
            PatchInstallPlan.Coverage.PARTIAL,
            TranslationLanguages.coverage("th06", "lang_pt", manifest)
        )
    }

    @Test
    fun `coverage is full only when nothing is blocked`() {
        val games = "\"th06\": ${pkgJson(verbatim = 5, unsupported = 0, jdiff = 0)}"
        val text = "{\"schema\":1,\"languages\":[{\"code\":\"lang_en\",\"games\":{$games}}]}"
        val manifest = LanguageRepository.parse(text)!!
        assertEquals(
            PatchInstallPlan.Coverage.FULL,
            TranslationLanguages.coverage("th06", "lang_en", manifest)
        )
        assertEquals(
            TranslationLanguages.Availability.AVAILABLE,
            TranslationLanguages.availability("th06", "lang_en", manifest)
        )
    }

    @Test
    fun `without a manifest the structural rules still apply`() {
        // Offline / nothing cached: nothing downloaded yet, but the
        // language must not vanish merely because the manifest is absent.
        // The fetch failure then surfaces on the row, not as a silent gap.
        assertEquals(
            TranslationLanguages.Availability.AVAILABLE,
            TranslationLanguages.availability("th14", "lang_pt", null)
        )
        assertEquals(
            TranslationLanguages.Availability.TITLE_TAKES_NO_PATCH,
            TranslationLanguages.availability("th075", "lang_pt", null)
        )
        assertEquals(PatchInstallPlan.Coverage.NONE, TranslationLanguages.coverage("th14", "lang_pt", null))
    }

    @Test
    fun `th08 structural rules beat the manifest`() {
        // No overlay package is ever built for TH08, so the manifest has
        // no th08 entry; English stays available through the native pack
        // and everything else stays refused even with a manifest in hand.
        val manifest = manifestWithPtPackages()
        assertEquals(
            TranslationLanguages.Availability.AVAILABLE,
            TranslationLanguages.availability("th08", "lang_en", manifest)
        )
        assertEquals(
            TranslationLanguages.Availability.ENGLISH_ONLY_TITLE,
            TranslationLanguages.availability("th08", "lang_pt", manifest)
        )
    }

    @Test
    fun `the catalogue only offers languages the server publishes`() {
        // Verified against srv.thpatch.net/<code>/patch.js (2026-12-19):
        // lang_br, lang_mx and lang_zt 404 there, so offering them promised
        // installs that could never succeed. Portuguese is one pack.
        assertTrue("lang_pt" in TranslationLanguages.catalogue)
        assertTrue("lang_br" !in TranslationLanguages.catalogue)
        assertTrue("lang_mx" !in TranslationLanguages.catalogue)
        assertTrue("lang_zt" !in TranslationLanguages.catalogue)
        assertTrue(TranslationLanguages.description("lang_pt").contains("Brazil"))
    }

    @Test
    fun `the default language is the one the installer treats as built in`() {
        // TH08 installs English through the engine; every other language, TH08
        // included, goes through the patch downloader. Both sides read this constant.
        assertEquals(TouchPreferences.TRANSLATION_LANGUAGE_DEFAULT, TranslationLanguages.DEFAULT)
        assertEquals("lang_en", TranslationLanguages.DEFAULT)
    }
}
