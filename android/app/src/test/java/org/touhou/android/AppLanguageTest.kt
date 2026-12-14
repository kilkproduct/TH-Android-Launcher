package org.touhou.android

import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element

/**
 * Keeps "add a language without touching the app" true by checking it.
 *
 * Localisation is data, and data drifts silently: a key added to the English file and
 * forgotten in Japanese shows English text inside a Japanese screen, a locale in
 * [AppLanguage.supported] that has no folder falls back to English with no warning, and
 * `locales_config.xml` can disagree with the picker so a language is missing from one of
 * the two places it can be chosen. None of that breaks the build, and none of it is
 * visible without a device set to that language — so it is asserted here instead.
 *
 * The rules checked, each one a way a translation goes wrong:
 *  1. every other language has exactly the keys English has, and no keys English does not;
 *  2. every language in [AppLanguage.supported] has a folder, and every folder is listed;
 *  3. `locales_config.xml` lists exactly the languages the picker offers;
 *  4. no shipped string is blank;
 *  5. every `R.string.name` used in the sources exists in the English file.
 */
class AppLanguageTest {

    @Test
    fun `language tags are normalised to a shipped choice or to english`() {
        // The launcher ships in English: an install that never chose, or that stored a
        // language this build no longer has, is English rather than the device's locale.
        assertEquals("en", AppLanguage.normalize(null))
        assertEquals("en", AppLanguage.normalize(""))
        assertEquals("en", AppLanguage.normalize("   "))
        assertEquals("en", AppLanguage.normalize("xx-YY"))
        // A language this build does not ship falls back to English, never to the
        // device. Hindi and Arabic are the live examples: neither has a
        // `values-hi/` or `values-ar/` folder, so neither is offered. (This assertion
        // used to name Italian, which then became a shipped language and turned the
        // test red on a branch that had not touched localisation at all — assert the
        // languages with no folder, not whichever one happens to be newest.)
        assertEquals("en", AppLanguage.normalize("hi"))
        assertEquals("en", AppLanguage.normalize("ar"))
        assertEquals("en", AppLanguage.normalize("HI"))
        // A shipped language is returned as it is spelled in the option list, so a
        // stored "JA" still selects Japanese.
        assertEquals("ja", AppLanguage.normalize("ja"))
        assertEquals("ja", AppLanguage.normalize("JA"))
        assertEquals("it", AppLanguage.normalize("it"))
        assertEquals("it", AppLanguage.normalize("IT"))
        assertEquals("zh-CN", AppLanguage.normalize("zh-CN"))
        assertEquals("zh-CN", AppLanguage.normalize("zh-cn"))
    }

    @Test
    fun `following the device is an explicit choice, not the default`() {
        // Only the stored sentinel means "follow the device". An unset preference is
        // English, so the two cannot be confused.
        assertTrue(AppLanguage.isSystem(AppLanguage.SYSTEM))
        assertFalse(AppLanguage.isSystem(null))
        assertFalse(AppLanguage.isSystem("en"))
        assertFalse(AppLanguage.isSystem("ja"))
    }

    @Test
    fun `every shipped language has the same keys as english`() {
        val english = stringsIn(valuesDir("values"))

        supportedFolders().forEach { (qualifier, dir) ->
            assertEquals(
                "values-$qualifier: keys differ from the English file",
                english.keys,
                stringsIn(dir).keys,
            )
        }
    }

    @Test
    fun `no shipped string is blank`() {
        (listOf("values" to valuesDir("values")) + localeFolders()).forEach { (name, dir) ->
            stringsIn(dir).forEach { (key, value) ->
                assertTrue("$name: '$key' is blank", value.isNotBlank())
            }
        }
    }

    @Test
    fun `every language folder is offered and every offer has a folder`() {
        // values/ is the default language, so only the *other* languages have a folder
        // of their own.
        assertEquals(
            "res/values-*/strings.xml and AppLanguage.supported disagree",
            AppLanguage.supported.map { it.qualifier }.filter { it != AppLanguage.DEFAULT_QUALIFIER }.toSet(),
            localeFolders().map { it.first }.toSet(),
        )
        // And the default one is readable, or every other file is being diffed against
        // something that no longer exists.
        assertTrue(stringsIn(valuesDir("values")).isNotEmpty())
    }

    @Test
    fun `locales_config lists exactly the languages the picker offers`() {
        val configured = localeConfig()
        assertTrue("no <locale> entries were read at all", configured.isNotEmpty())
        assertFalse("a <locale> has no name", configured.any { it.isBlank() })
        assertEquals(
            "res/xml/locales_config.xml and AppLanguage.supported disagree",
            AppLanguage.supported.map { it.qualifier }.toSet(),
            configured,
        )
    }

    @Test
    fun `every R string the sources use is defined`() {
        val defined = stringsIn(valuesDir("values")).keys
        val used = referencedStringNames()
        assertTrue("no R.string references found; the check would pass silently", used.isNotEmpty())
        assertEquals(
            "strings used by the app but missing from res/values/strings.xml",
            emptySet<String>(),
            used - defined,
        )
    }

    @Test
    fun `translations keep english's format placeholders`() {
        // `Importing %1$s game files...` passes one argument. A translation that drops
        // `%1$s` silently loses the game code; one that invents `%2$s` throws
        // MissingFormatArgumentException the moment the screen is drawn. Neither is
        // visible without a device set to that language.
        val english = stringsIn(valuesDir("values"))
        supportedFolders()
            .filter { (qualifier, _) -> qualifier != AppLanguage.DEFAULT_QUALIFIER }
            .forEach { (qualifier, dir) ->
                val other = stringsIn(dir)
                english.forEach { (key, englishText) ->
                    assertEquals(
                        "values-$qualifier: '$key' has different format placeholders than English",
                        placeholders(englishText),
                        placeholders(other.getValue(key)),
                    )
                }
            }
    }

    @Test
    fun `no string is defined and never used`() {
        // A key nothing reads is a key someone translated for nothing, and the first
        // symptom is a screen that still shows English with its translation sitting in
        // the resources. A manifest reference counts as use: app_name is the launcher's
        // label and is never named from Kotlin.
        val defined = stringsIn(valuesDir("values")).keys
        val used = referencedStringNames() + manifestStringNames()
        assertEquals(
            "strings defined in res/values/strings.xml that nothing uses",
            emptySet<String>(),
            defined - used,
        )
    }

    // ── reading the resource files ──────────────────────────────────────

    /** The module directory, whether the tests run from `android/app` or the repo root. */
    private fun resDir(): File {
        val candidates = listOf(File("src/main/res"), File("android/app/src/main/res"))
        candidates.firstOrNull { it.isDirectory }?.let { return it }
        // Gradle can put the working directory elsewhere; walk up to the module.
        var dir: File? = File("").absoluteFile
        while (dir != null) {
            val candidate = File(dir, "android/app/src/main/res")
            if (candidate.isDirectory) return candidate
            val moduleCandidate = File(dir, "src/main/res")
            if (moduleCandidate.isDirectory) return moduleCandidate
            dir = dir.parentFile
        }
        throw IllegalStateException("cannot find src/main/res from ${File("").absolutePath}")
    }

    private fun valuesDir(name: String) = File(resDir(), name)

    /** Locale folders that ship a strings.xml, with `values-zh-rCN` normalised to `zh-CN`. */
    private fun localeFolders(): List<Pair<String, File>> =
        resDir().listFiles().orEmpty()
            .filter { it.isDirectory && it.name.startsWith("values-") }
            .filter { File(it, "strings.xml").isFile }
            .map { folderQualifier(it.name.removePrefix("values-")) to it }
            .sortedBy { it.first }

    private fun supportedFolders(): List<Pair<String, File>> =
        AppLanguage.supported.map { option ->
            val dir = if (option.qualifier == AppLanguage.DEFAULT_QUALIFIER) {
                valuesDir("values")
            } else {
                valuesDir("values-" + folderName(option.qualifier))
            }
            option.qualifier to dir
        }

    /** `zh-CN` is `values-zh-rCN` on disk: Android writes a region as `r` + region. */
    private fun folderName(qualifier: String): String {
        val parts = qualifier.split('-')
        return if (parts.size == 1) {
            qualifier
        } else {
            parts[0] + parts.drop(1).joinToString("") { "-r" + it }
        }
    }

    /** And back: `zh-rCN` is the qualifier `zh-CN`. */
    private fun folderQualifier(folder: String): String {
        val parts = folder.split('-')
        if (parts.size < 2) return folder
        // Only the `r`-prefixed pieces are regions; anything else (night, sw600dp) is not
        // a language and is filtered out by the key-parity test's folder list already.
        return parts.mapIndexed { index, part ->
            if (index > 0 && part.startsWith("r") && part.length > 1) part.drop(1) else part
        }.joinToString("-")
    }

    /**
     * A namespace-aware parser, because one of the two files uses a namespace.
     *
     * `DocumentBuilderFactory` is namespace-unaware by default, and on such a document
     * `getAttributeNS` returns "" for every attribute: the locale test read three
     * `<locale>` elements, got `android:name` as "" from each, and reported the picker
     * as `[]` — a set holding one empty string prints exactly like an empty set.
     */
    private fun parse(file: File): org.w3c.dom.Document {
        val factory = DocumentBuilderFactory.newInstance()
        factory.isNamespaceAware = true
        return factory.newDocumentBuilder().parse(file)
    }

    private fun stringsIn(dir: File): Map<String, String> {
        val file = File(dir, "strings.xml")
        assertTrue("missing ${file.path}", file.isFile)
        val document = parse(file)
        val nodes = document.getElementsByTagName("string")
        val entries = (0 until nodes.length).map { index ->
            val element = nodes.item(index) as Element
            element.getAttribute("name") to element.textContent
        }
        // associate() would quietly keep the last of two same-named <string> elements.
        assertEquals("duplicate keys in ${file.path}", entries.size, entries.map { it.first }.distinct().size)
        return entries.toMap()
    }

    private fun localeConfig(): Set<String> {
        val file = File(resDir(), "xml/locales_config.xml")
        assertTrue("missing ${file.path}", file.isFile)
        val document = parse(file)
        val nodes = document.getElementsByTagName("locale")
        return (0 until nodes.length)
            .map { index ->
                val element = nodes.item(index) as Element
                // The attribute is `android:name`, so it is namespaced; a plain
                // getAttribute("name") returns "" and would compare an empty set
                // against the picker's list and always fail.
                element.getAttributeNS(ANDROID_NS, "name").ifEmpty { element.getAttribute("name") }
            }
            .toSet()
    }

    private companion object {
        const val ANDROID_NS = "http://schemas.android.com/apk/res/android"
    }

    /** The positional arguments a string formats, e.g. `[%1$s, %2$d]` in sorted order. */
    private fun placeholders(text: String): List<String> =
        Regex("""%\d+\$[sd]""").findAll(text).map { it.value }.sorted().toList()

    /** `@string/foo` in the manifest. */
    private fun manifestStringNames(): Set<String> {
        val manifest = File(resDir().parentFile, "AndroidManifest.xml")
        assertTrue("missing ${manifest.path}", manifest.isFile)
        return Regex("""@string/([A-Za-z0-9_]+)""")
            .findAll(manifest.readText())
            .map { it.groupValues[1] }
            .toSet()
    }

    /** `R.string.foo` in any Kotlin or Java source of the module. */
    private fun referencedStringNames(): Set<String> {
        val sourcesRoot = File(resDir().parentFile, "java")
        if (!sourcesRoot.isDirectory) return emptySet()
        val pattern = Regex("""\bR\.string\.([A-Za-z0-9_]+)""")
        return sourcesRoot.walk()
            .filter { it.isFile && (it.extension == "kt" || it.extension == "java") }
            .flatMap { file -> pattern.findAll(file.readText()).map { it.groupValues[1] } }
            .toSet()
    }
}
