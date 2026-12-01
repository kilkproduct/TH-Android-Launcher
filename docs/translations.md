# Translations

The launcher can install an English translation for a title from
[Touhou Patch Center](https://www.thpatch.net/). It is an explicit action on a
title's page — **Install English translation** — never automatic, and never
bundled with the app.

## What the button does

1. Fetches the patch manifest from the Touhou Patch Center content server
   (`https://srv.thpatch.net/<repository>/<patch>/patch.js`).
2. Reads the manifest with `ThcrapPatch.parse`, rejecting anything that is not a
   well-formed manifest rather than guessing.
3. Resolves what the patch actually ships. thcrap manifests usually do not list
   their files; the server generates `files.js` for each published folder, mapping
   names to `[size, crc32]`, and that is what a thcrap client reads. The listing is
   used when the manifest is silent about files, and a manifest that names its own
   files wins. A missing listing is tolerated; a network error while fetching it is
   not.
4. Keeps only the files the engine will actually open — for TH06, the
   `*CM.dat`…`*TL.dat` archives (`PatchInstallPlan.installableFiles`).
5. Downloads each file over HTTPS, writes it to `.incoming-<name>`, then renames
   it over the installed archive (`TranslationInstaller.install`). An interrupted
   download therefore leaves the original archive intact.
6. Names each installed file after the archive already present, so a patch that
   ships `KOUMAKYO_TL.dat` replaces an install whose file is `紅魔郷TL.dat`
   instead of adding a second candidate for the same role
   (`PatchInstallPlan.installedNameFor`).

The game directory is not otherwise touched: the manifest, patch metadata and
images are fetched or skipped, never written into the install.

## Why replacement rather than thcrap

thcrap translates the Windows games by loading a DLL into the running process and
patching code and text in memory. That mechanism is x86 Windows-only and cannot
work in this arm64 native port. What a patch also ships is replacement game
data, and the engine already resolves archive names case-insensitively with
aliases, so overwriting the archives the engine opens is enough. No engine change
is involved, and no third-party code executes inside the app.

## What is supported, and what is not

| Title | Data-file translation | Why |
| --- | --- | --- |
| TH06 | Yes | Dialogue is in the TL archive and endings in ED; both are separate files the engine opens. |
| TH07 | No, and the button is not shown | TH07 keeps its script inside `th07.dat`, so shadowing files cannot change the text. Offering a button that installs nothing useful would be worse than not offering it. |

`PatchInstallPlan.supportedFor` is the single gate for both the UI and the
installer, so the two cannot disagree.

## Licensing

Patch content is published under CC BY-SA 4.0. It is downloaded by the user's
request, stored in the app's private data directory, and credited here and in the
README. The APK ships none of it.

## Verification status

`ThcrapPatchTest` and `TranslationInstallerTest` pin manifest parsing, the
generated listing's format, file selection, name mapping, atomic replacement,
refusal to install into a game that was never imported, refusal of patches with
nothing loadable, and the fact that a failed download leaves the original archive
untouched. They run against a stub server, so they prove the pipeline's behaviour,
not that a specific live patch installs.

### Unverified against the live server

The sandbox this was written in cannot reach `srv.thpatch.net`, so the exact shape
of `patch.js` and `files.js` for `thpatch/lang_en` was never observed. The code
accepts either source and tolerates either being informative or silent, but two
things remain assumptions:

- that the folder is reached at `<repository>/<id>/` on the content server;
- that TH06 translation data exists there as whole replacement `.dat` archives,
  rather than only as byte patches applied in memory to a Windows process.

If the first is wrong the button reports a fetch error instead of installing
anything wrong. If the second is wrong it reports "ships no files this game can
load" and writes nothing. Neither can corrupt an existing install, because the game
directory is only written through a temporary file and a rename after a successful
download. Confirming both against the live server, and then loading the result in
the game on a device, is the remaining step.
