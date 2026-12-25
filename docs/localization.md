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
| **Translation language** | a *game's* text, via a thcrap patch | `<shared>/languages/<id>/`, `TranslationInstaller` |

They are independent on purpose: a Japanese player may want an English launcher and
Japanese DDC text, or the reverse.

## Game translation patches (thcrap)

Separate from the launcher UI: **Settings → Game Languages** downloads a thcrap
patch from Touhou Patch Center (`srv.thpatch.net`) and installs it under the
shared storage root's `languages/<id>/` — resolved by `GameStorage` to the
app's own `Android/media/org.touhou.android/` directory on API 29+
(fallbacks: app-specific external files, then internal storage; the same
root's `saves/<id>/` holds every game's saves). `TranslationInstaller` owns
the pipeline:

1. **Discovery** probes `patch.js` manifests (HEAD for the code list, GET for
   metadata). A transport failure (offline) is reported as such, never as an
   empty catalogue. `offersFor` reads the game's candidate patches; if no
   manifest can be read at all it throws instead of claiming none exists.
2. **Dependencies** declared in the root manifest (`dependencies`, e.g.
   `nmlgc/base_tsa`) are resolved transitively before anything is written.
   The live server layout is flat — `nmlgc/base_tsa` is served at
   `/base_tsa/` — so the bare id is tried first. A dependency whose manifest
   cannot be read aborts the install; one with no `files.js` listing (as
   `base_tsa` is today) contributes no files.
3. **Download** goes to `<languages>/<id>/.lang-staging/`; every body is verified
   against its declared `Content-Length` (a truncated or empty body is an
   error, not a file), capped at 64 MiB, and — when the server's `files.js`
   published one — against its declared size and unsigned CRC32. A checksum
   mismatch is retried like a truncated transfer (up to 3 attempts), then
   fails the whole install with nothing committed. Recoverable transport
   failures (timeouts, HTTP 429/5xx) retry with backoff; a definitive 404
   does not. Progress aggregates the published sizes across all files when
   every size is known (so the bar sweeps 0→100% over the whole pack), and
   otherwise falls back to per-file Content-Length totals.
4. **Commit** moves the previous pack's entries aside (`.thpatch-old`
   backup), moves the staged tree and TH06 archive replacements into the
   languages folder, and writes the `.installed` marker (`patch=`, `deps=`,
   `files=`, `skipped=`) last. Any failure before the marker leaves the
   previous install untouched. Legacy installs under `<games>/<id>/thpatch/`
   are copied into the languages folder on first launch (`GameStorage`
   migration; TH06's translated archives follow only behind their marker)
   and engines keep probing the legacy folder as a fallback.

### Which languages upstream actually publishes (verified 2026-12-19)

Probed live against `srv.thpatch.net/<code>/patch.js` and each pack's generated
`files.js` listing. Published packs: `lang_en`, `lang_es`, `lang_fr`, `lang_de`,
`lang_it`, `lang_pt`, `lang_nl`, `lang_pl`, `lang_ru`, `lang_uk`, `lang_zh`,
`lang_ja`, `lang_ko`, `lang_vi`, `lang_id`, `lang_hu` — exactly the launcher's
offered catalogue (`TranslationLanguages.catalogue`), plus a probe list for
codes the server may publish later. `lang_br`, `lang_mx` and `lang_zt` return
404 and are **not** offered: listing a pack the server has never published made
Install fail after the user was promised it could succeed. (French and German
declare a dependency on `lang_en`; the installer's dependency resolution
handles that, with the English base installed alongside.)

Upstream manifests publish no per-game list, so availability is derived from
the server's own `files.js` listing — its `<gameId>/` path prefixes and entry
kinds (`PatchInstallPlan.coverage`):

- **FULL** — every listed entry for the game can be applied here.
- **PARTIAL** — image/text entries load; `.jdiff` dialogue and scripts are
  skipped and counted. Installable, and the settings row says "partial"
  *before* the download, never after.
- **SCRIPTS-ONLY** — entries exist but none can be applied (dialogue diffs /
  thcrap scripts only). Shown as unavailable; installing would download a pack
  and change nothing on screen.
- **NONE** — the listing has no entries for the game: unavailable for it.

A language is never hidden merely because its files are not downloaded yet:
before discovery answers (offline, still probing), the structural rules apply
(named games take patches or not, TH08 English-only, TH075 takes none), and
discovery only ever narrows that with the server's own listing.

**Portuguese, specifically.** There is one upstream pack, `lang_pt` (European
and Brazilian contributors alike — Brazilian title translations such as
*Touhou: Vinheta da Noite Eterna* ship in it); no separate Brazilian pack
exists to offer. Verified coverage in `lang_pt/files.js`: partial for TH06,
07, 08, 10, 12, 13, 14, 15, 16, 17, 18 (menu images load where present;
dialogue is `.jdiff` and skipped); scripts-only for TH20 (just
`musiccmt.js`/`spells.js`/`stonetext.js` — nothing loadable); **no Portuguese
at all for TH09, TH11 or TH19** (no listing prefixes). TH07.5 (Immaterial and
Missing Power) likewise has no Portuguese pack upstream — its thcrap profile
offers Russian, Simplified/Traditional Chinese and literal English — and this
launcher's TH075 engine reads only its `.dat` archives in any case, so TH075
takes no overlay patch at all. (Do not confuse thcrap's `th135` — Hopeless
Masquerade — with this launcher's TH075.)

### What installs, and what cannot

thcrap packs mix three entry kinds. Verbatim replacements (images, text,
message/archive files) load through each engine's `thpatch/` probe and are
installed. `.jdiff` dialogue diffs and `.js` scripts are data for thcrap's
hook engine — per-game code that rewrites message files on the fly — which
the launcher's engines do not implement; those entries are **skipped and
counted** (marker `skipped=N`, and the install summary says so) instead of
being written as inert files under a success marker. `musiccmt.js` is the
one exception: it is converted to the `musiccmt.txt` TH06/TH07 read.

Consequence per title: classic games (TH06–TH16) are verbatim-dominated and
translate fully in packs that ship their dialogue verbatim. TH17/TH19/TH20
dialogue is mostly `.jdiff`, so their installed packs currently localize
images/UI text while dialogue stays in the original language until a jdiff
applicator exists — and a pack that is scripts-only for a title (verified:
`lang_pt` on TH20) is shown as unavailable rather than installed. TH08 is
special: its engine carries a compiled-in English pack, so only English is
offered there. TH075's engine reads only its two `.dat` archives (no loose
overlay probe), so no title patch is offered for it.

Engine overlay coverage (the shared languages dir is probed first, then the
legacy `<data>/thpatch/`; within a root, full engine-relative path first,
basename as fallback where the engine historically used one). Probe paths
below are relative to whichever root is being checked:

| Title | Reader | Probe |
| --- | --- | --- |
| TH06 | `th06_android_storage.cpp` | `thpatch/<path>` (+ entry-name fallback) |
| TH07 | `th07_android_filesystem.cpp` | `thpatch/<entry>` + basename |
| TH09 | `th09_android_assets.cpp` | `thpatch/<name>` + basename |
| TH10 | `th10_android_platform.cpp` via `th10_engine.cmake` | `thpatch/<name>` + basename |
| TH11 | `th11_android_platform.cpp` | `thpatch/<name>` + basename |
| TH12 | `th12_engine.cmake` (`Archive.cpp`) | `thpatch/<name>` + basename/lowercase |
| TH13 | `th13_engine.cmake` | `thpatch/<key>` |
| TH14 | `th14_engine.cmake` (`TH14_THPATCH_DIR`) | `thpatch/` root + engine name |
| TH15 | `th15_engine.cmake` (`ApplicationState::read`) | `thpatch/<name>` + basename |
| TH16 | `th16_engine.cmake` (`Archive.hpp`) | `thpatch/<name>` + lowercase |
| TH17 | `th17_engine.cmake` (web `ApplicationState::read`) | `thpatch/<requested>` + basename |
| TH19 | `th19_engine.cmake` (`read_asset`) | `thpatch/<rel>` |
| TH20 | `th20_engine.cmake` (WASI `path_open`) | read-only data opens prefer `thpatch/<rel>` |

## Save Manager (backups)

Live saves stay per game under `<shared>/saves/<game-id>/`. Backups are plain
`.zip` files under `<shared>/backups/` (`GameStorage.backupsRoot`), next to
`saves/` and `languages/`:

- **Export** (Settings → Export saves, or per game in Settings → Save
  backups) writes the zip straight into `backups/` — no picker, the file is
  immediately visible in any file manager and listed in the manager. Names:
  `<game>-saves-<yyyymmdd-hhmm>.zip`, or `all-titles-saves-*.zip` for
  export-all.
- **Format v2**: one entry per backed-up file under `<game-id>/…`, preserving
  the exact filenames and directory structure the engine wrote (the whole
  per-game save directory, minus diagnostics litter: `last_error.txt`,
  storage probes, half-copied `.migrating` temps), plus `manifest.json`:

  ```json
  {"format":"touhou-launcher-saves","formatVersion":2,"gameId":"th08",
   "createdAt":"2026-12-19T12:00:00Z","titles":["th08"],
   "files":[{"path":"th08/scoreth08.dat","size":4096,"crc32":123456789}]}
  ```

  `gameId` names the single title a per-game backup belongs to (null for
  export-all); `crc32` is the unsigned CRC32 of each file's bytes. Legacy v1
  archives (`manifest.txt`, no checksums) still import.
- **Import / Restore** (picker, or Restore in the manager) is validated
  before anything is written (`SaveArchive.restoreValidated`): a recognised
  manifest must be present, every declared file must be in the zip with
  matching size+CRC32, and every path must resolve inside its own game's
  save directory (the `replay/` segment canonicalises to lowercase). A
  failure restores nothing and says why. On success, the affected games'
  current saves are first zipped to `backups/pre-restore-<stamp>.zip`, then
  files are replaced atomically (temp + rename) — one game's backup can
  never touch another game's saves, and a restore is always reversible.
- **Manage**: the manager lists every zip in `backups/` (newest first) with
  restore / rename / delete, per-game export buttons for the titles that
  currently have saves, and an export-all action.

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
