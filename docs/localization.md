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

Done: the mechanism, the picker, the system integration, and the tests that keep a
translation honest.

Extracted so far — each one a whole unit, with Japanese and Simplified Chinese:

- **Settings → Language** (the picker itself).
- **Stage (library) screen**: top bar (`Settings`, with and without an error-log dot),
  the action deck (`Ready` / `Not imported`, the import/translation progress line,
  `Log`, `Play THxx` / `Import files`, `Manage`), and the cover strip's spoken state
  (`ready to play` / `not imported`).
- **Settings screen**: every section title, every row label and description, every
  explanatory paragraph, the app-update state line, the storage and save notes, the
  credits headings, and the arrow-pad help. `Play`/`Export`/`Import` and the rest of the
  Settings copy therefore follow the chosen language.

Sentences that used to be concatenated in Kotlin are format strings now
(`%1$s` / `%1$d`), which is what lets word order change per language: `Export writes
every title's scores...`, `Install %1$s patch`, `Edit layout (%1$d changed)`, and the
arrow-pad descriptions. One of them — "No imported title can show %1$s. TH08 only
takes the built-in English pack..." — was two resources joined by a trailing space;
it is one string now, because a translation that trims or moves the space would have
silently glued two sentences together.

Two of those look like details and are not: the accessibility strings are built in
`semantics { }` blocks, which are not composable, so the translated text is resolved in
composition and captured — a `stringResource` call inside the block does not compile;
and `Play THxx` is a format string (`%1$s`), which is why placeholders are now tested.

Remaining — the UI still says most of its copy inline in Kotlin:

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

The per-file literal counts, top of the list first:

```
LauncherScreens.kt       96 (app shell 50, title sheet 11, font setup 10, ...)
MainActivity.kt         178
AppUpdater.kt           128
FolderGameImporter.kt    90
Th09NetplayClient.kt     61
CreditsCatalog.kt        61
LaunchReport.kt          41
Th08PatchNative.kt       37
```

Logic-layer copy lives in `LauncherUiLogic.kt` (`stageSummary`, the import notices) and
in `MainActivity`: those strings are assembled outside composition, so they take
`context.getString(...)` rather than `stringResource(...)`.

Rules while extracting:

- One key per sentence, named by screen and role: `settings_save_export`,
  `library_import_button`. Never name a key after its English text.
- A string built from parts is still one string: use positional arguments
  (`%1$s`, `%2$d`) rather than concatenating translated fragments in Kotlin, because
  word order differs between languages.
- Diagnostics stay in English: log lines, launch-report bodies and native error text
  are for bug reports, not for reading in the UI.
