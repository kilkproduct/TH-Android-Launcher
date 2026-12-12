# Localization

The launcher's own UI is translated with Android resources. Nothing about *which*
language is shown lives in a screen, so adding one never touches application logic.

## What is already in place

| Piece | File | Role |
| --- | --- | --- |
| English copy (the default language) | `android/app/src/main/res/values/strings.xml` | every user-visible string |
| Translations | `android/app/src/main/res/values-<qualifier>/strings.xml` | the same keys, translated |
| The list of languages | `AppLanguage.supported` | what Settings offers |
| The same list for Android | `android/app/src/main/res/xml/locales_config.xml` | what the system per-app language screen offers (API 33+) |
| Applying the choice | `MainActivity.attachBaseContext` → `AppLanguage.wrap` | resolves every string in the chosen language |
| The picker | Settings → **Language** | stores the choice and recreates the activity |
| The guard | `android/app/src/test/java/org/touhou/android/AppLanguageTest.kt` | fails the build when a translation is incomplete |

`values/` **is** English (`AppLanguage.DEFAULT_QUALIFIER`). Every other language is a
`values-*` folder. A translation is a copy of the English file with the same keys.

## Adding a language

Four steps, none of them in a screen or in logic:

1. Copy `android/app/src/main/res/values/strings.xml` to
   `android/app/src/main/res/values-<qualifier>/strings.xml` and translate the values.
   Keep every `name` exactly as it is. Qualifier examples: `ja`, `ko`, `pt-rBR`
   (Android writes a region as `r` + region: `zh-CN` is the folder `values-zh-rCN`).
2. Add one row to `AppLanguage.supported`:
   ```kotlin
   Option("pt-BR", "Português (Brasil)"),
   ```
   The second field is the language's **endonym** — its own name, in its own script.
   It is deliberately not a translated string: someone who switched the app to a
   language they cannot read must still be able to find their own language in the list.
3. Add one line to `android/app/src/main/res/xml/locales_config.xml`:
   ```xml
   <locale android:name="pt-BR" />
   ```
4. Run the unit tests. `AppLanguageTest` reports any key that is missing, extra, or
   blank, and any disagreement between the three lists.

Nothing else changes: the Settings list is drawn from `AppLanguage.supported`, so the
new language appears there on the next build.

## Two different "languages"

| Setting | What it changes | Where it lives |
| --- | --- | --- |
| **Language** (this document) | what the launcher itself draws | Android resources, `AppLanguage` |
| **Translation language** | a *game's* text, via a thcrap patch | `<games>/<id>/thpatch/`, `TranslationInstaller` |

They are independent on purpose: a Japanese player may want an English launcher and
Japanese DDC text, or the reverse.

## Status

The mechanism, the picker, the system integration and the completeness test are done.
The English file currently holds the strings that were extracted first — the Language
section — because the rest of the UI still uses inline Kotlin literals:

```
LauncherScreens.kt      228 candidate UI strings
MainActivity.kt         178
AppUpdater.kt           128
FolderGameImporter.kt    90
Th09NetplayClient.kt     61
CreditsCatalog.kt        61
LaunchReport.kt          41
Th08PatchNative.kt       37
…                       ~1226 across the module
```

Extracting the remainder is mechanical and independent per screen: move the literal
into `values/strings.xml`, read it with `stringResource(R.string.name)` in a composable
(or `context.getString(...)` off the composition), and add the translation to each
`values-*` folder. `AppLanguageTest` fails until every folder has the new key, so a
screen cannot be half-extracted and shipped silently.

Rules while extracting:

- One key per sentence, named by screen and role: `settings_save_export`,
  `library_import_button`. Never name a key after its English text.
- A string built from parts is still one string: use positional arguments
  (`%1$s`, `%2$d`) rather than concatenating translated fragments in Kotlin, because
  word order differs between languages.
- Diagnostics stay in English: log lines, launch-report bodies and native error text
  are for bug reports, not for reading in the UI.
