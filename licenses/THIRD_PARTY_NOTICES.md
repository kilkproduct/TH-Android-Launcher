# Third-party notices and provenance status

The current app integrates a native Kotlin launcher, TH06 data-import/PBG3 validation code, and the pinned TH07 C++/SDL3 engine. No original Touhou game data, textures, audio, fonts, saves, replays, or translations are included. Users import their own data through Android's document picker. The repository has no top-level license declaration for its authored launcher/importer/adapter code; do not infer a license for those files from any engine's license.

## Integrated engine

- **TH07 engine:** [`some100/th07`](https://github.com/some100/th07), pinned commit `7f16bd47c81abb3d10865022dcb722cd3e2cfb08`, submodule path `android/app/src/main/cpp/th07-upstream`. The upstream project and nested vendored dependencies retain their own license notices. CI builds the integrated stack for `arm64-v8a`; this is package/build evidence, not device gameplay or audio acceptance. Review the checked-out upstream license and dependency notices before redistribution.
- **SDL3, SDL3_image, SDL3_ttf and FreeType:** pinned upstream submodules used by TH07. Their license texts/notices are maintained in the corresponding submodule sources; the app build does not vendor a separate copy outside those pinned sources.
- **Other TH07 runtime components:** miniaudio, `stb_image`, and related upstream source dependencies remain part of the pinned engine source as indicated by its notices. The exact legal attribution and completeness must be confirmed from the pinned submodule before publishing a distributable build.

## Discovery candidates, not integrated dependencies

- `CNTianQi233/th06-sdl2` and `GensokyoClub/th06` are source-discovery candidates recorded in [`docs/engine-catalogue.md`](../docs/engine-catalogue.md). They are not linked into this APK. Their licenses/provenance have not been fully cleared for collection use.
- TH08 has no source or runtime integration in this branch. Its previous files were removed because Phase 3 is blocked; historical references in the architecture audit are not current dependencies.

## Distribution warning

The CI workflows build artifacts but do not establish complete third-party legal review or device playability. Do not publish a binary until the exact pinned source trees, transitive dependencies, notices, licensing obligations, and corresponding-source delivery have been reviewed. No stable release is evidenced by this file.
