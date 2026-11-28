# TH07 native Android port notes

## Selected upstream and startup path

The engine is [`some100/th07`](https://github.com/some100/th07), branch `reallyportable`, exact commit `7f16bd47c81abb3d10865022dcb722cd3e2cfb08` (recorded as the `android/app/src/main/cpp/th07-upstream` gitlink). This is the actual C++17 game port, not a demo/reconstruction: native PBG4 game systems, SDL3/GLES3 renderer, original 640×480 coordinate space, fixed 60 Hz simulation accumulator, native `Touch` handler, SDL keyboard/gamepad, and miniaudio.

Android startup sequence:

1. Existing launcher imports and validates user-owned TH07 1.00b data to `filesDir/games/th07`, then enables Play.
2. `Th07GameActivity` extends the pinned SDLActivity Java glue in package `org.touhou.android`; SDL loads `libSDL3.so` and `libmain.so` within the existing application.
3. The unmodified native `SDL_AppInit` initializes config, creates the fullscreen landscape GLES window, sets up game/audio systems, and registers the upstream game chain. `SDL_AppIterate` invokes the upstream game renderer/logic; `SDL_AppEvent` routes upstream SDL input and lifecycle behavior.
4. SDLActivity owns the Android surface/context callbacks. Android background/foreground events retain upstream game pausing/touch-cancel behavior and additionally suspend/resume miniaudio. Android `AudioManager` focus changes use the same native device-control path.
5. SDL callback completion invokes `SDL_AppQuit`, which releases engine/audio resources and writes config; the Activity finishes back to the existing launcher.

The project does not impose `engine_contract.h`'s separate tick/render surface ABI on this SDL callback engine. The upstream simulation loop remains native; Kotlin only launches the Activity and handles Android audio focus.

## Private paths and import compatibility

The local native filesystem adapter replaces only the platform filesystem glue at build time:

- Game assets: `filesDir/games/th07/` (the importer-validated `th07.dat`, `thbgm.dat`, `msgothic.ttc`).
- Mutable config, score, replays and screenshots: `filesDir/saves/th07/`, separate from the replaceable imported data.
- No external-storage API or desktop fallback is used by this Android adapter.

`Supervisor::LoadGameData` requires `th07.dat` to be a PBG4 archive containing `th07_0100b.ver`. Its game filesystem looks up `thbgm.fmt`; the importer validates that record-aligned PBG4 payload and the bounded format-name terminator. The source also checks the little-endian THBGMDAT header (`0x5641575a`, version 1, format `0x700`), now checked during import. `msgothic.ttc` is checked for a TrueType/OpenType signature. Every PBG4 index and payload stream is bounds/decompression checked before the atomic import swap. Synthetic PBG4 fixtures are used in CI; no original data is included or needed in CI.

The pinned upstream `Lzss::Compress` reinitializes its dictionary for each stream, but `Lzss::Decompress` omitted the corresponding reset. The CMake overlay emits a build-tree copy with the per-stream dictionary initialization restored and fails configuration if the expected upstream anchor changes. This is a format correctness fix; it does not change the engine ABI or simulation timing.

## Android dependency pin and license audit

The source uses the following pinned submodules, initialized explicitly by CI (not recursive blanket checkout):

| Component | Revision | License / build use |
|---|---|---|
| TH07 upstream | `7f16bd47c81abb3d10865022dcb722cd3e2cfb08` | CC0-1.0 |
| SDL3 | `f87239e71e42da91ca317a12eefb82cfbf3393eb` (3.4.12) | SDL zlib-style license |
| SDL3_image | `bec9134a26c7d0f31b36d6083c25296e04cabff5` (3.4.4) | SDL zlib-style license; bundled stb_image (MIT or public domain) handles JPEG (PNG backend disabled) |
| SDL3_ttf | `a1ce3670aec736ecbf0936c43f2f0cc53aa61e5b` (3.2.2) | SDL zlib-style license |
| FreeType | `9973564cfa63763a3e4ac67c09147899539b1e07` (2.13.2 line) | FreeType License (FTL) selected; optional zlib/bzip2/png/HarfBuzz/Brotli integrations disabled |
| miniaudio | upstream `src/miniaudio.h`, v0.11.25 | MIT-0 or public domain; Android AAudio/OpenSL backend |

The Android CMake profile enables SDL_image's STB backend and JPEG/PNG loading, builds SDL_ttf with vendored FreeType, and disables unused SDL_image codec stacks and SDL_ttf HarfBuzz/PlutoSVG dependencies. Thus the disabled SDL_image recursive submodules (AVIF/JXL, libjpeg, codecs) are not linked. FreeType's optional feature dependencies are disabled by the pinned SDL_ttf CMake profile. Exact license files and the machine-readable inventory are in `licenses/` and `android/app/src/main/assets/licenses/`.

Other source candidates inspected: `some100/th07` `main` `4878bf0e42a9280ef44735eb0517d4fda7cb6e04` (32-bit Windows/MSVC 2002); `portable` `13fca73f728f8c9dfa8cb86786d267ba326324e3` (SDL2); Switch `saekaze/th07-switch` `7ba9a5b106a500f65d380db526d2b5553558878f`; PSP `kan8223-dotcom/th07-psp-native` `06cd8cbdced9a489c4cbe316c7846ec6ffc3a4e5`; desktop `Cirno-Labs/opentouhou` `f0aa115a6fba06e151d7566c079cc17406fb81f7`; and TypeScript `AgentMystia/th07_web` `3d92f7c2c61630958a7d8732608106b666873d32`. None are runtime dependencies.

## Current verification status

- **Builds:** not yet verified for Android ARM64; no Android SDK/NDK/JDK/Gradle was available in the local environment when this integration was authored. GitHub Actions has been configured to initialize exact submodules and build it, but a successful workflow result is still required.
- **Launches:** not verified. The manifest/activity/native loader path is integrated, but no emulator/device has run it.
- **Playable Alpha:** no.
- **Playable:** no.

No real TH07 installation, title-screen render, menu, gameplay, touch/gamepad, Android audio output/focus, surface recreation, pause/resume or return-to-launcher test has occurred. These claims must wait for actual workflow and physical ARM64 device evidence. A passing synthetic validator test is not engine/runtime evidence.
