package org.touhou.android

import android.content.Context
import android.content.SharedPreferences
import android.content.res.Configuration
import android.os.LocaleList
import java.util.Locale

/**
 * The language the launcher itself is drawn in.
 *
 * This is separate from [TouchPreferences.TRANSLATION_LANGUAGE], which selects a
 * thcrap patch for a *game*: one decides whether Settings says "Language" or "言語",
 * the other decides whether DDC's dialogue comes out in English.
 *
 * A language is nothing but a qualifier on Android resources. Everything the UI says
 * lives in `res/values/strings.xml`, a translation lives in `res/values-<qualifier>/`,
 * and this object only chooses which of those folders the activity reads. Adding
 * Italian is therefore `values-it/strings.xml` plus one row in [supported] and one
 * line in `res/xml/locales_config.xml` — no screen, and no logic, changes.
 *
 * Translation completeness is enforced rather than assumed: `AppLanguageTest` fails
 * when a locale is missing a key, and when [supported] and `locales_config.xml`
 * disagree.
 */
internal object AppLanguage {

    /** The preference this is stored in, inside the launcher's own preferences file. */
    const val KEY = "app_language"

    /** Stored value meaning "follow the device", which is the default. */
    const val SYSTEM = ""

    /**
     * The language `res/values/` is written in.
     *
     * English is the fallback copy every other language is diffed against, so it is not
     * duplicated into a `values-en/` folder: `values/` *is* English. Every other
     * language lives in `values-<qualifier>/`.
     */
    const val DEFAULT_QUALIFIER = "en"

    /**
     * One selectable language: the resource qualifier it maps to, and the name to
     * show for it.
     *
     * [nativeName] is deliberately not a string resource. A language is listed under
     * the name its own speakers use — a player who has set the app to Japanese and
     * wants to change it back must be able to recognise "English" on that screen,
     * which a translated name would not give them. [SYSTEM] is the exception: it
     * describes the device's setting, so the UI draws it from a resource.
     */
    data class Option(val qualifier: String, val nativeName: String)

    /**
     * Every language this build ships, in menu order.
     *
     * Keep in step with `res/xml/locales_config.xml`, which is what Android's own
     * per-app language screen (API 33+) reads. The test asserts the two agree.
     */
    val supported: List<Option> = listOf(
        Option(DEFAULT_QUALIFIER, "English"),
        Option("zh-CN", "简体中文"),
        Option("es", "Español"),
        Option("pt-BR", "Português (Brasil)"),
        Option("ru", "Русский"),
        Option("ja", "日本語"),
        Option("de", "Deutsch"),
        Option("fr", "Français"),
        Option("ko", "한국어"),
        Option("it", "Italiano"),
        Option("tr", "Türkçe"),
        Option("vi", "Tiếng Việt"),
        Option("id", "Bahasa Indonesia"),
        Option("pl", "Polski"),
        Option("zh-TW", "繁體中文"),
        Option("pt", "Português"),
        Option("nl", "Nederlands"),
        Option("uk", "Українська"),
        Option("sv", "Svenska"),
        Option("cs", "Čeština"),
        Option("da", "Dansk"),
        Option("no", "Norsk"),
        Option("fi", "Suomi"),
        Option("he", "עברית"),
        Option("ar", "العربية"),
        Option("hi", "हिन्दी"),
        Option("bn", "বাংলা"),
        Option("ta", "தமிழ்"),
        Option("th", "ไทย"),
        Option("ms", "Bahasa Melayu"),
        Option("fil", "Filipino"),
    )

    /**
     * The stored value, made safe to use.
     *
     * The launcher ships in English, so an install that has never chosen a language is
     * English whatever the device is set to: the same text in the same place on every
     * phone, which is what makes a bug report readable. Following the device is a choice
     * a player makes, not the default.
     *
     * A value this build does not ship (an older install, a locale that was removed, a
     * hand-edited preferences file) falls back to English for the same reason, rather
     * than to the device.
     */
    fun normalize(stored: String?): String {
        val value = stored?.trim().orEmpty()
        if (value.isEmpty()) return DEFAULT_QUALIFIER
        return supported.firstOrNull { it.qualifier.equals(value, ignoreCase = true) }?.qualifier
            ?: DEFAULT_QUALIFIER
    }

    /**
     * True when [stored] explicitly means "follow the device".
     *
     * Only the stored [SYSTEM] sentinel counts: an absent or unrecognised value is
     * English, not the device.
     */
    fun isSystem(stored: String?): Boolean = stored?.trim() == SYSTEM

    /** The [Locale] a qualifier names, or null for [SYSTEM]. */
    fun localeFor(qualifier: String): Locale? {
        val value = normalize(qualifier)
        return if (value == SYSTEM) null else Locale.forLanguageTag(value)
    }

    /**
     * A context whose resources resolve in the chosen language.
     *
     * Applied in [MainActivity.attachBaseContext], which is the one place Android
     * lets an activity choose the configuration its views are inflated with. [SYSTEM]
     * returns [base] untouched, so the device's own choice keeps working exactly as
     * it did before this setting existed.
     */
    fun wrap(base: Context, stored: String?): Context {
        // "" is the sentinel for the device's own language; anything else, including an
        // unset preference, is a shipped language and resolves to its locale.
        val value = stored ?: return base
        if (value.trim() == SYSTEM) return base
        val locale = localeFor(value) ?: return base
        val configuration = Configuration(base.resources.configuration)
        configuration.setLocales(LocaleList(locale))
        return base.createConfigurationContext(configuration)
    }

    /** The stored choice, read without an activity (the preference file is app-wide). */
    fun read(preferences: SharedPreferences): String = normalize(preferences.getString(KEY, null))
}
