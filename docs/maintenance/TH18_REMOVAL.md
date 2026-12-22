# TH18 removal

Date: 2026-12-19 (maintenance pass)

## What was there

TH18 (Touhou 18: Unconnected Marketeers) was advertised as playable in the
launcher README matrix (✅) and on the home grid, backed by a clean-room
C++17/SDL3 engine that replaced `owo-aya/th18` (unlicensed). In practice the
engine never verified as a working port of the game: it was a fake/stub
implementation that only presented the appearance of support. The licensing
note in `THIRD_PARTY_LICENSES/README.md` also recorded that the borrowed
project had been replaced because it carried no open-source license.

This document records the complete removal of that implementation so the
launcher no longer claims TH18 support it cannot deliver.

## Inventory (what was removed and where)

Deleted files:

- `android/app/src/main/cpp/th18/` — the native engine
  (`th18_android_main.cpp`, `th18_assets.cpp/.hpp`, `th18_engine_test.cpp`,
  `th18_renderer.cpp/.hpp`, `th18_sim.cpp/.hpp`).
- `android/app/src/main/cpp/th18_engine.cmake` — native build wiring.
- `android/app/src/main/java/org/touhou/android/Th18GameActivity.java`
  (activity + manifest entry, incl. the `:th18` process block in
  `AndroidManifest.xml`).
- `Th18ImportRules.kt`, `Th18InstallValidation.kt`, `Th18LaunchConfig.kt`,
  `Th18Native.kt`, `Th18TouchBoard.kt`.
- `android/app/src/main/res/drawable-nodpi/th18_poster.webp`.
- `android/app/src/test/java/org/touhou/android/Th18ImportAndValidationTest.kt`.

Shared-file edits (TH18 lines removed; everything else untouched):

- `cpp/CMakeLists.txt` — `th18_engine.cmake` include.
- `cpp/jni_bridge.cpp` — `Th18Native.isValidContentArchive/isValidBgmArchive`
  JNI exports.
- `GameRegistry.kt` — the `"th18"` branch of `isImported`, and `"th18"`
  removed from the `hasEnglishPatch` overlay list.
- `LauncherTheme.kt` — TH18 `TitleMeta` (catalog 17 → 16 titles).
- `FolderGameImporter.kt` — `"th18"` from the supported list, the TH18
  validation block, the `needsTh18Repair` shortcut, and the `"th18"` music
  branch.
- `FolderImport.kt` — TH18 plan branch.
- `FontInstaller.kt`, `BundledFont.kt` — `"th18"` install target and
  `TH18_NAME` (the shared `msgothic.ttc` asset stays for other titles).
- `ThcrapPatch.kt` — `"th18"` from the supported-games set.
- `CreditsCatalog.kt` — TH18 engine credit and the "TH18 engine" phrase in
  the app credit.
- `MainActivity.kt` — `th18Installed/th18FontInstalled/th18Patched` state,
  `reportTh18Error()`, the `th18` launch branch, font/patch scans.
- `LauncherScreens.kt` — TH18 params/maps, `gameFilesLabel`,
  `optionalFilesSummary` list, and the title-name map entry.
- `scripts/check-apk.sh` — `th18` from `required_libraries`, the Th18 JNI
  expectations, and the `libth18.so` SDL_main check.
- `native/CMakeLists.txt` — the `th18_engine_test` host CTest target that
  compiled the deleted engine sources (caught by the final dry-run).
- Docs — `README.md` TH18 row now ❌❌; `THIRD_PARTY_LICENSES/README.md`
  rewritten to record that the clean-room engine was removed because it
  never verified; `docs/th095-ci-triage.md` mention dropped.
- Tests — `Th18ImportAndValidationTest.kt` deleted; catalog size assertion
  in `LauncherUiLogicTest.kt` 17 → 16 (and the matching floor in
  `scripts/test_th095_engine_contract.py`); `SaveRootsTest.kt` TH18 line
  removed.

## Approach

The instruction for this pass was to remove the fake implementation
cleanly — not to hide it in the UI while leaving a registered backend, and
not to break shared infrastructure. Concretely:

- The playable registry entry is gone, so TH18 is simply not a title this
  launcher offers. There is no new "unsupported" catalogue entry and no new
  UI surface: matching the README ❌❌ row, TH18 is unsupported rather than
  playable, and importing or launching it is no longer possible through the
  launcher.
- Shared infrastructure that other titles depend on (the bundled font
  asset, the SAF importer, thcrap patching, the JNI bridge shape) was kept;
  only TH18-specific wiring was removed from those files.

## Verification

- No `th18`/`Th18`/`TH18` references remain in code, native build files,
  manifests, scripts, or workflows (the only prose mentions left are the
  removal notes in `THIRD_PARTY_LICENSES/README.md` and this document).
- No file named `*th18*` remains in the tree.
- All `scripts/test_*.py` suites pass, including
  `test_th095_engine_contract.py` with its catalog-size pin updated to 16.
- The Kotlin compilation check passes; the full Android unit-test suite and
  APK builds run in CI (the maintainer environment has no JDK/Android SDK).

## Future work

If a real, licensed TH18 engine becomes available, re-adding TH18 means:
a new `TitleMeta`, import/validation rules, a launch activity/config, a
poster, and the catalog-size assertions moving back up together. See
`UPDATER_AUDIT.md` for the companion maintenance work in this pass.
