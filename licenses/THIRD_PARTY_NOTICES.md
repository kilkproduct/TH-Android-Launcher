# Third-party notices and provenance

No original Touhou game data, textures, audio, font, save, replay, translation, or copyrighted derivative is bundled or downloaded. The Android app does not contain game data; users import their own selected TH07 1.00b data into private app storage. No root project license is declared for this repository's original host/importer/adapter code.

## Included source/runtime components

- **TH07 engine:** `some100/th07`, branch `reallyportable`, commit `7f16bd47c81abb3d10865022dcb722cd3e2cfb08`, included as a pinned git submodule. Upstream root license: CC0-1.0 (`android/app/src/main/assets/licenses/TH07-CC0-1.0.txt`). The C++ game engine, SDL app callbacks, renderer, gameplay systems, touch controls and miniaudio integration are compiled natively. Local CMake-generated patches restore per-stream LZSS dictionary initialization and adapt Android filesystem/audio focus without modifying the pinned submodule checkout.
- **SDL3:** `f87239e71e42da91ca317a12eefb82cfbf3393eb` (3.4.12), SDL zlib-style license. Native library is built into the app and SDL Android Java glue from this pinned revision is included under `org.libsdl.app` (`SDL3-zlib.txt`).
- **SDL3_image:** `bec9134a26c7d0f31b36d6083c25296e04cabff5` (3.4.4), SDL zlib-style license. Built with its bundled stb_image decoder for PNG/JPEG (`SDL3_image-zlib.txt`, `stb_image-MIT-or-Unlicense.txt`). Unused optional codec backends and their recursive submodules are disabled and not linked.
- **SDL3_ttf:** `a1ce3670aec736ecbf0936c43f2f0cc53aa61e5b` (3.2.2), SDL zlib-style license (`SDL3_ttf-zlib.txt`).
- **FreeType:** `9973564cfa63763a3e4ac67c09147899539b1e07` (2.13.2 line), built from the pinned SDL_ttf submodule; FreeType License (FTL) selected, license alternatives preserved in `FreeType-license-options.txt`. SDL_ttf's build profile disables optional zlib, bzip2, PNG, HarfBuzz and Brotli integrations; optional PlutoSVG is also disabled.
- **miniaudio:** upstream `src/miniaudio.h` v0.11.25, compiled by upstream `SoundPlayer.cpp`; the header offers MIT-0 or public-domain licensing. Its Android AAudio/OpenSL backends provide native output.
- **stb_image:** bundled in SDL3_image 3.4.4 (`src/stb_image.h`), MIT or Unlicense; the exact alternatives are included in the APK notices.

The upstream submodules and the exact CMake feature profile are listed in `dependencies.json` and `docs/games/th07/port-notes.md`. CI initializes only the pinned engine, SDL3, SDL3_image, SDL3_ttf and FreeType submodules required by the selected build; optional nested codecs/font shapers are disabled. Re-audit the dependency closure if any feature flags or pins change.

## Other references and tooling

- **TH06 PBG3 format compatibility:** independently written in-repository check based on inspection of `CNTianQi233/th06-sdl2` commit `01642ba2690a6ab559e29268f5e1c1ed322e9e82` (CC0-1.0); no source copied. TH06 source reference `GensokyoClub/th06` commit `52ee51b5fdefdbbcd1710cdcc0bc14178bdcc7b8` (CC0-1.0), not linked.
- **PBG4 LZSS format:** bounded preflight implementation is original code; Mark Nelson's 1996 MIT-licensed implementation was used as an algorithm/provenance reference, not copied.
- **Android SDK/NDK, libc++, CMake, Gradle, AGP, Kotlin Gradle plugin, JDK, JUnit and GitHub Actions:** versioned in `dependencies.json`; toolchain/test dependencies, not original game data.
- **SDL2 / SDL2_image / SDL2_mixer:** not used by the TH07 runtime; the selected engine uses SDL3.

Original game files and community translations/modifications can have separate rights. This notice is not legal advice or a statement that a user's possession or use is authorized in any jurisdiction.
