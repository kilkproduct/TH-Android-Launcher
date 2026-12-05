# Touhou Android Native Collection

A single native Android app (`org.touhou.android`) with a Kotlin launcher and 14 native `arm64-v8a` game engines covering **Touhou 06–17, 19, and 20** (TH06 and TH07 run in the app process; TH08–TH17, TH19, and TH20 each run in an isolated `:thXX` process):

| Title | Native Engine | Upstream Source & License |
| --- | --- | --- |
| TH06 — Embodiment of Scarlet Devil | `libth06.so` (C++ / SDL2 / GLES2) | `GensokyoClub/th06` (GPL-3.0) |
| TH07 — Perfect Cherry Blossom | `libmain.so` (C++ / SDL3 / GLES3) | `some100/th07` (CC0-1.0) |
| TH08 — Imperishable Night | `libth08.so` (Rust / wgpu / winit / cpal) | `kauri-off/th08-rs` (GPL-3.0-or-later) |
| TH09 — Phantasmagoria of Flower View | `libth09.so` (C++ / SDL3 / GLES3) | `Ritosa2333/th09` (MIT) |
| TH10 — Mountain of Faith | `libth10.so` (C++ / SDL2 / GLES3) | `saekaze/th10-switch` / `Ritosa2333/th10` (CC0-1.0 / MIT) |
| TH11 — Subterranean Animism | `libth11.so` (C++ / SDL2 / GLES3) | `saekaze/th11-switch` / `Ritosa2333/th11` (CC0-1.0 / MIT) |
| TH12 — Undefined Fantastic Object | `libth12.so` (C++ / SDL2 / GLES3) | `saekaze/th12-switch` / `Tweet-META` (CC0-1.0 / MIT) |
| TH13 — Ten Desires | `libth13.so` (C++ / SDL3 / GLES3) | `Ritosa2333/eagler-touhou` (MIT) |
| TH14 — Double Dealing Character | `libth14.so` (C++ / SDL3 / GLES3) | `Ritosa2333/eagler-touhou` (MIT) |
| TH15 — Legacy of Lunatic Kingdom | `libth15.so` (C++ / SDL2 / FreeType / GLES3) | `saekaze/th15-switch` (CC0-1.0 / MIT) |
| TH16 — Hidden Star in Four Seasons | `libth16.so` (C++ / SDL3 / GLES3) | `Ritosa2333/eagler-touhou` (MIT) |
| TH17 — Wily Beast and Weakest Creature | `libth17.so` (C++ / SDL2 / SDL2_ttf / GLES3) | `saekaze/th17-switch` / `eagler-touhou` (CC0-1.0 / MIT) |
| TH18 — Unconnected Marketeers | Clean-room native C++17 / SDL3 / GLES3 (`android/app/src/main/cpp/th18`) | Native `libth18.so` in `:th18` (THA1/ZWAV runtime reader, ANM/THTX + `thbgm.fmt`/`thbgm.dat` streaming, Ability Card Market, 360° touch controls); physical-device verification with retail data pending |
| TH19 — Unfinished Dream of All Living Ghost | `libth19.so` (C++ / SDL3 / GLES3) | `Ritosa2333/eagler-touhou` (MIT) |
| TH20 — Fossilized Wonders | `libth20.so` (wasm2c C + C++ / SDL2 / FreeType / GLES3) | `saekaze/th20-switch` / `eagler-touhou` (CC0-1.0 / MIT) |

CI builds the `arm64-v8a` APK with all 14 native engines and `libth06_validation.so`, and checks 16 KiB ELF page alignment, JNI exports, JVM unit tests, Android lint, native CTest archive validators, and APK data-exclusion rules. Physical-device gameplay and audio playback are only confirmed for TH06 and TH07; TH08–TH20 runtime testing on physical hardware remains open.

## Current work and evidence

- [Architecture audit](docs/architecture-audit.md)
- [Reusable engine discovery process](docs/engine-discovery.md)
- [TH06–TH20 engine catalogue](docs/engine-catalogue.md)
- [Engine selection policy](docs/engine-selection-policy.md)
- [Engine integration guide](docs/engine-integration-guide.md)
- [Native Android architecture](docs/android-native-architecture.md)
- [Audio and music findings](docs/audio-and-music.md)
- [Translations](docs/translations.md)
- [Game compatibility matrix](docs/game-compatibility-matrix.md)
- [TH06 port notes](docs/games/th06/port-notes.md) · [TH06 import guide](docs/import/th06.md)
- [TH07 port notes](docs/games/th07/port-notes.md) · [TH07 import guide](docs/import/th07.md)
- [Android ARM64 build instructions](docs/build-android.md)
- [Testing and device-acceptance status](docs/testing/th06.md)
- [Signed release workflow](docs/release.md)
- [Third-party notices](licenses/THIRD_PARTY_NOTICES.md) and [dependency inventory](licenses/dependencies.json)

The launcher, SAF importers and native engine integrations are separate responsibilities. No original game data, saves, replays or derived game assets are bundled or downloaded. The app does ship one **redistributable** font (M PLUS 1p, SIL OFL 1.1) so the games can draw their text without the player supplying one; the proprietary font the originals used, `msgothic.ttc`, is not bundled and can only be installed from a copy the player already owns. Users provide their own game files. Optional English translations are fetched from [Touhou Patch Center](https://www.thpatch.net/) by an **Install English translation** button on a title's page; the app downloads the patch's game-data archives and replaces the copies the engine loads, so no third-party code runs inside the app. Patch content is CC BY-SA 4.0 and credited in the app; no patch content is bundled in the APK. The currently configured release APK includes only `arm64-v8a`, because this is the only ABI with prior CI evidence for the integrated TH07 native stack. See the catalogue and testing records before treating any game as playable.

**Copyright Concerns**

If you believe any content in this repository infringes your copyright or violates licensing requirements, please contact:

**Email:** kilkproduct@protonmail.com

See [TAKEDOWN_REQUESTS.md](./TAKEDOWN_REQUESTS.md) for details on submitting a request.
