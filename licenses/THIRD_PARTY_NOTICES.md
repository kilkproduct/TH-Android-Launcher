# Third-party notices and provenance

This repository contains no original Touhou game data, textures, audio, fonts, binaries, or executable TH06 engine code. The app does not download game files. The user imports their own selected installation to private application storage.

## Included or referenced software

- **Android foundation and importer code:** original code in this repository, no external source files vendored. This repository has no root `LICENSE`; these new files have no project license declared here and should not be treated as Apache-2.0 or otherwise permissively licensed.
- **TH06 PBG3 format compatibility:** implementation is independently written in this repository based on inspection of the PBG3 format parser in `CNTianQi233/th06-sdl2` at commit `01642ba2690a6ab559e29268f5e1c1ed322e9e82`. That repository's root license is CC0-1.0. No source file from it is copied into this repository. The resulting import check is not a general-purpose PBG3 extraction library.
- **TH06 source reviewed for file-role and layout requirements:** `CNTianQi233/th06-sdl2` at `01642ba2690a6ab559e29268f5e1c1ed322e9e82`, CC0-1.0; and `GensokyoClub/th06` at `52ee51b5fdefdbbcd1710cdcc0bc14178bdcc7b8`, CC0-1.0. Both are source references only, not code linked or copied.
- **Android platform APIs, Android NDK/Clang, libc++, CMake, Gradle, Android Gradle Plugin, Kotlin Gradle plugin and JDK:** toolchain/platform dependencies specified by version in `dependencies.json`; their upstream licenses apply. They are not committed binaries.
- **JUnit 4.13.2:** configured for unit testing, JUnit License 3.0; no JUnit runtime is packaged in the release APK.
- **SDL2 / SDL2_image / SDL2_mixer:** not integrated, bundled, or included in the current APK. No version/license combination is yet selected for Phase 1 engine integration.

Original game files and third-party community translations/modifications can have separate rights. This notice is not legal advice or a statement that a user's possession or use is authorized in any jurisdiction.
