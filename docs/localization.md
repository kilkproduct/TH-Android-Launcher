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

Separate from the launcher UI: **Settings → Game Languages** installs a thcrap
language pack built from Touhou Patch Center's published patches and distributed
from this launcher's own language repository (the `languages/` folder on
this repository's `language-data` branch; see *Language repository* below). The installed pack lives under the
shared storage root's `languages/<id>/` — resolved by `GameStorage` to the
app's own `Android/media/org.touhou.android/` directory on API 29+
(fallbacks: app-specific external files, then internal storage; the same
root's `saves/<id>/` holds every game's saves). `TranslationInstaller` owns
the on-device pipeline:

1. **Discovery** fetches `manifest.json` from this repository's
   `language-data` branch (`languages/manifest.json`, served raw by
   GitHub; the on-device cache of the last good manifest is the fallback). The manifest
   — not a probe — says which languages exist and which games each ships a
   package for, with the package's SHA-256. When a signing key is pinned in
   the app, the manifest's signature is verified first (see *Language
   repository*). With no manifest reachable and nothing cached, the
   language list shows the repository error and still offers the built-in
   catalogue names; an install attempt then fails on the row
   ("<language> failed to be fetched") instead of pretending anything
   downloaded.
2. **Dependencies** (`nmlgc/base_tsa`, `lang_en` under `lang_fr`, …) are
   resolved at packaging time in CI and merged into each package
   (dependencies first, the selected patch last, so its files win). The
   closure is recorded in the manifest (`patches`) and reinstalls from the
   single package.
3. **Download** streams the one package zip to a temp file bounded by the
   exact size the manifest declared, computing SHA-256 as it goes. A size
   or SHA-256 mismatch — corruption or tampering — is retried like a
   truncated transfer (up to 3 attempts), then fails the install with
   nothing extracted. Recoverable transport failures (timeouts, HTTP
   429/5xx) retry with backoff; a definitive 404 does not. Progress reports
   the download against the manifest size, then extraction against the
   summed entry sizes.
4. **Install** extracts loadable entries into
   `<languages>/<id>/.lang-staging/` (archives at its root, loose files
   under its `thpatch/`) — per-entry cap 64 MiB, unsafe entry names fail
   the whole install — then **commits**: the previous pack's entries move
   aside (`.thpatch-old` backup), the staged tree and TH06 archive
   replacements move in, and the `.installed` marker (`patch=`, `deps=`,
   `files=`, `skipped=`, `source=language-repository`, `sha256=`) is
   written last. Any failure before the marker leaves the previous install
   untouched. Legacy installs under `<games>/<id>/thpatch/` are copied into
   the languages folder on first launch (`GameStorage` migration; TH06's
   translated archives follow only behind their marker) and engines keep
   probing the legacy folder as a fallback.

### Which languages upstream actually publishes (verified 2026-12-19)

Probed live against `srv.thpatch.net/<code>/patch.js` and each pack's generated
`files.js` listing. Published packs: `lang_en`, `lang_es`, `lang_fr`, `lang_de`,
`lang_it`, `lang_pt`, `lang_nl`, `lang_pl`, `lang_ru`, `lang_uk`, `lang_zh`,
`lang_ja`, `lang_ko`, `lang_vi`, `lang_id`, `lang_hu` — exactly the launcher's
offered catalogue (`TranslationLanguages.catalogue`) — the same sixteen CI
packages into this launcher's repository. `lang_br`, `lang_mx` and `lang_zt`
return 404 and are **not** offered: listing a pack nobody publishes made
Install fail after the user was promised it could succeed. (French and German
declare a dependency on `lang_en`; the packager merges the dependency
closure into each package, with the English base installed underneath. A
language upstream publishes later enters by adding its code to both
catalogues — the packager's and the app's — which a contract test keeps in
step, not by probing.)

Upstream manifests publish no per-game list, so the packager derives each
package's counts from the server's own `files.js` listing — its `<gameId>/`
path prefixes and entry kinds — using the same classification the installer
applies (`PatchInstallPlan`), and the manifest carries those counts. The app
derives coverage from them (`TranslationLanguages.coverage`):

- **FULL** — every upstream entry for the game is packaged and every packaged
  entry can be applied here.
- **PARTIAL** — image/text entries load; `.jdiff` dialogue was excluded at
  packaging time and/or scripts are skipped at install. Installable, and the
  settings row says "partial" *before* the download, never after.
- **SCRIPTS-ONLY** — the package exists but nothing in it can be applied
  (dialogue diffs / thcrap scripts only). Shown as unavailable; installing
  would download a pack and change nothing on screen.
- **NONE** — the manifest lists no package for the game: unavailable for it.

A language is never hidden merely because its files are not downloaded yet:
before a manifest answers (offline, still fetching), the structural rules
apply (named games take patches or not, TH08 English-only, TH075 takes none),
and a manifest — fresh or cached-stale — only ever narrows that with the
packager's verified counts. With neither, installs fail on the row with
"<language> failed to be fetched" rather than vanishing quietly.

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
the launcher's engines do not implement. `.jdiff` entries are **excluded when
CI builds the packages** (the manifest counts them per package as
`jdiffExcluded`, so a dialogue-less package reads PARTIAL, never FULL), and
anything unapplyable that still arrives (thcrap `.js` scripts) is
**skipped and counted** at install (marker `skipped=N`, install summary says
so) instead of being written as inert files under a success marker.
`musiccmt.js` is the one exception: it is converted to the `musiccmt.txt`
TH06/TH07 read.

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

## Language repository (this launcher's own distribution)

Game translations are **not** downloaded from Touhou Patch Center at install
time. CI repackages the upstream thcrap patches into per-(language, game)
zips, verifies them, and commits them to the **`language-data` branch** of
this repository under `languages/`, together with `manifest.json`. The app
discovers languages from that manifest and downloads/installs from there —
never from thpatch, a GitHub Release, or a CI artifact. The upstream server is a build-time input only, so a
thpatch outage no longer breaks installs. (TH08's native English pack,
compiled by `libth08.so` from upstream, is the one engine-internal
exception — it cannot be an overlay zip.)

### Upstream model (what is being repackaged)

From the thcrap documentation (`docs.thpatch.net`):

- A *patch* is a folder with `patch.js` (id, title, `dependencies`) and a
  server-generated `files.js` mapping every shipped path to a bare CRC32,
  a `[size, crc32]` pair, or `null` (deleted server-side).
- *Repositories* group patches (`thpatch/lang_en`, `nmlgc/base_tsa`, …).
  Language packs live in the `thpatch` repo (generated from the
  thpatch.net wiki); shared machinery (`base_tsa`, `script_latin`, …)
  lives in `nmlgc`, served from `mirrors.thpatch.net/nmlgc/<id>/` and
  mirrored flat on the patch server. `lang_fr`/`lang_de` depend on
  `lang_en`.
- *Stacking*: dependencies install first, the selected patch's files win
  on collision; a `null` entry in a later `files.js` deletes the file.

### Layout and manifest format

In git: `languages/manifest.json` — the catalogue skeleton (schema,
attribution, the 16 languages; `games` empty, `"status": "catalogue"`).
It is documentation and a sync starting point; the app never reads it.

Published (branch `language-data`, folder `languages/`): `manifest.json`
(`"status": "published"`), one `lang_<code>-<game>.zip` per package, and
optionally `manifest.json.sig`. The branch is the only distribution home.
It is created by the first real (non-dry) publish; until then the app
honestly reports the repository as unreachable (catalogue names only).
The main/source branch never carries translation binaries.

```json
{
  "schema": 1,
  "status": "published",
  "generatedAt": "2026-12-19T00:00:00Z",
  "source": { "name": "Touhou Patch Center (thpatch)" },
  "languages": [
    {
      "code": "lang_en", "shortCode": "en", "name": "English", "patch": "lang_en",
      "games": {
        "th06": {
          "file": "lang_en-th06.zip",
          "sha256": "…64 hex…",
          "sizeBytes": 723,
          "patches": ["nmlgc/base_tsa", "nmlgc/base_tasofro", "nmlgc/script_latin", "lang_en"],
          "files": 6, "verbatim": 4, "unsupported": 2, "jdiffExcluded": 1
        }
      }
    }
  ]
}
```

Field rules (the app validates all of them and rejects the whole manifest
on any violation — it is the trust root for every byte that follows):

- `schema` must be one the build supports (currently 1); newer schemas
  are refused rather than guessed at.
- `sha256` is the expected digest of the zip bytes; `sizeBytes` its exact
  length. `files == verbatim + unsupported` always.
- `verbatim` counts entries the launcher can load (incl. TH06 `.dat`
  archives); `unsupported` counts packaged thcrap scripts skipped at
  install; `jdiffExcluded` counts upstream `.jdiff` diffs left out.
- `games` lists only games upstream actually ships files for. The shared
  root `stringdefs.js` alone never creates a package.
- TH08 never appears: its English pack is native-compiled upstream.

### Building and publishing

`scripts/build_language_packages.py` (stdlib-only Python):

1. Resolves each language's dependency closure from `patch.js` files
   (flat `/<id>/`, then `/<repo>/<id>/`, then the nmlgc mirror).
2. Downloads every `files.js` entry and verifies size/CRC32 against the
   published integrity — a persistent mismatch fails the build loudly.
3. Merges per game (dependencies first; deletions honoured), classifies
   with a port of `PatchInstallPlan` (kept in step by contract tests),
   excludes `.jdiff`, and writes deterministic zips (sorted entries, DOS
   epoch timestamps, fixed attributes) so identical upstream state yields
   identical SHA-256s.
4. Writes `manifest.json` with per-package SHA-256/size/counts.

Downloads are paced and retried with generous backoff: upstream is a small
community server that refuses bursts mid-build. CI also persists the
CRC-verified payloads between runs (`actions/cache`, `--cache-dir`); every
cached byte is re-verified against the upstream integrity before use, so a
refused run resumes where it left off instead of starting over.

The workflow's `languages` job runs the script's tests, builds from the
live upstream, re-verifies the built set (`scripts/verify_language_packages.py`:
every manifest entry resolves to a zip with matching size/SHA-256/counts —
any mismatch stops the publish), signs when provisioned, and — on non-dry
runs only — commits the set to `language-data/languages/`, replacing the
previous set wholesale. Dry runs publish nothing (but still exercise the
real fetch and verification).

### Signing (one-time owner setup)

Manifests are trusted because they arrive over HTTPS from this repository
*and* every package is checked against the manifest's SHA-256. Hardening
the manifest itself takes one owner action:

1. Generate an RSA-2048 keypair (`openssl genpkey -algorithm RSA -pkeyopt
   rsa_keygen_bits:2048`).
2. Add the private key as the `LANGUAGE_MANIFEST_SIGNING_KEY_PEM`
   repository secret. CI signs `manifest.json` when the secret exists
   (`manifest.json.sig`, SHA256withRSA) and self-verifies before publishing.
3. Paste the public key (SPKI, base64) into
   `LanguageRepository.MANIFEST_PUBLIC_KEY_SPKI_BASE64` and ship a release.

App behaviour meanwhile: with no pin set, manifests are accepted over
HTTPS only (the bootstrap window). Once a valid signature has been seen,
the app persists that fact and refuses unsigned or badly-signed manifests
afterwards — a later compromise of the data branch alone cannot
downgrade installs. To rotate the key, ship the new pin in a release
while the old key still signs the branch's manifest, then switch the
secret.

### Runtime flow in the app

1. On startup (and on Refresh in Settings), `LanguageManifestFetcher`
   fetches the manifest from the `language-data` branch, validates it
   (+ signature when pinned), and atomically caches bytes + metadata
   (base URL, fetch time, signature-ever) under
   `filesDir/language-repository/`.
2. Total failure falls back to the cache, flagged stale in the UI
   ("Showing the cached language list…"); with no cache the language
   list shows the repository error and keeps the built-in catalogue
   names.
3. Install: look the `(language, game)` package up in the manifest
   (fetching fresh first if nothing is loaded), download from the *same
   base that served the manifest*, verify size + SHA-256 while streaming,
   then `TranslationInstaller` extracts/installs as described above.
4. Failures are never silent and never fake-success: the game's install
   row shows **"<Language> failed to be fetched"** with the cause beneath
   it (network error, HTTP code, checksum mismatch, missing package),
   the Install/Update button stays available for retry, and the detail
   lands in the error log.

Caps: manifest 4 MiB, per-entry 64 MiB, 20 000 entries / 512 MiB extracted
per package — the same order as the storage budgets elsewhere.

### Adding or updating languages

- **New upstream language**: add its code+name to `LANGUAGES` in
  `scripts/build_language_packages.py` *and* to
  `TranslationLanguages.catalogue`/`displayName` (a contract test fails
  until both agree); the next publish picks it up.
- **Upstream refresh**: nothing to edit — the next `languages` publish
  (any real release, or re-running the workflow) rebuilds from the live
  upstream and republishes. Regenerate the in-repo skeleton when the
  catalogue itself changes:
  `python3 scripts/build_language_packages.py --catalogue-only --out languages`.
- **Schema change**: bump `schema`, teach `LanguageRepository.parse`, and
  keep published manifests and apps on compatible versions (old apps
  refuse new schemas and keep using their cache).

### Troubleshooting

| Symptom | Likely cause | Fix |
| --- | --- | --- |
| "failed to be fetched" (network/HTTP) | offline, captive portal, package missing on the data branch | check connection; a missing package means that language/game is not published yet — the next real release republishes the whole set |
| "failed to be fetched" (Checksum mismatch) | corrupted download in transit | retry; a persistent mismatch means a bad publish — rebuild |
| Repository error banner, catalogue only | manifest unreachable and no cache yet | reconnect and Refresh; the first success seeds the cache |
| "cached language list" banner | repository unreachable right now | transient; Refresh when back online |
| Language listed but "does not cover" a game | upstream ships no package for that game | nothing to fix — that is upstream coverage |
| TH20 language "scripts only" | package is thcrap scripts/`.js` only | needs a jdiff/script applicator in the engines |

### Attribution and licensing

Packages are verbatim repacks of the Touhou Patch Center (thpatch)
language patches and the `nmlgc` shared patches, redistributed through
this repository so the launcher works without a live upstream dependency.
thcrap itself is public-domain (Unlicense); the patch *content* remains
subject to its upstream authors' terms. Attribution is preserved in the
manifest `source` block, in `scripts/build_language_packages.py`, and
here: thank you to Touhou Patch Center and every translation contributor.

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
translation honest. Game translations are distributed from this launcher's own
language repository (packages committed to this repository's
`language-data` branch, verified against a SHA-256 manifest) instead of
being downloaded from Touhou Patch Center at install
time; see *Language repository* above.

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
