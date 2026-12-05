# TH Android Launcher

A native Android launcher (`org.touhou.android`) built with Kotlin, Jetpack Compose, and 15 native `arm64-v8a` game engines covering **Touhou 06 through Touhou 20**. TH06 and TH07 run in the app process; TH08 through TH20 each run in an isolated `:thXX` process.

No original Touhou game data, music, saves, replays, or derived game assets are bundled or downloaded. Players import their own Windows game files through Android's Storage Access Framework document picker.

## Included native engines (TH06-TH20)

| Title | Native Engine | Upstream Repository | License |
| --- | --- | --- | --- |
| TH06: Embodiment of Scarlet Devil | `libth06main.so` (C++20 / SDL2 / GLES2) | [GensokyoClub/th06](https://github.com/GensokyoClub/th06) (`portable`) | GPL-3.0 |
| TH07: Perfect Cherry Blossom | `libmain.so` (C++17 / SDL3 / GLES3) | [some100/th07](https://github.com/some100/th07) (`reallyportable`) | CC0-1.0 |
| TH08: Imperishable Night | `libth08.so` (Rust / wgpu / winit / cpal) | [kauri-off/th08-rs](https://github.com/kauri-off/th08-rs) (`v0.2.1`) | GPL-3.0-or-later |
| TH09: Phantasmagoria of Flower View | `libth09.so` (C++17 / SDL3 / GLES3) | [Ritosa2333/th09](https://github.com/Ritosa2333/th09) | MIT |
| TH10: Mountain of Faith | `libth10.so` (C++17 / SDL2 / GLES3) | [saekaze/th10-switch](https://github.com/saekaze/th10-switch) / [Ritosa2333/th10](https://github.com/Ritosa2333/th10) | CC0-1.0 / MIT |
| TH11: Subterranean Animism | `libth11.so` (C++17 / SDL2 / GLES3) | [saekaze/th11-switch](https://github.com/saekaze/th11-switch) / [Ritosa2333/th11](https://github.com/Ritosa2333/th11) | CC0-1.0 / MIT |
| TH12: Undefined Fantastic Object | `libth12.so` (C++20 / SDL2 / GLES3) | [saekaze/th12-switch](https://github.com/saekaze/th12-switch) (Tweet-META / Ritosa2333 core) | CC0-1.0 / MIT |
| TH13: Ten Desires | `libth13.so` (C++17 / SDL3 / GLES3) | [Ritosa2333/eagler-touhou](https://github.com/Ritosa2333/eagler-touhou) (AgentMystia & YomotsuHisami core) | MIT |
| TH14: Double Dealing Character | `libth14.so` (C++17 / SDL3 / GLES3) | [Ritosa2333/eagler-touhou](https://github.com/Ritosa2333/eagler-touhou) | MIT |
| TH15: Legacy of Lunatic Kingdom | `libth15.so` (C++17 / SDL2 / FreeType / GLES3) | [saekaze/th15-switch](https://github.com/saekaze/th15-switch) | CC0-1.0 / MIT |
| TH16: Hidden Star in Four Seasons | `libth16.so` (C++17 / SDL3 / GLES3) | [Ritosa2333/eagler-touhou](https://github.com/Ritosa2333/eagler-touhou) | MIT |
| TH17: Wily Beast and Weakest Creature | `libth17.so` (C++17 / SDL2 / SDL2_ttf / GLES3) | [saekaze/th17-switch](https://github.com/saekaze/th17-switch) / [Ritosa2333/eagler-touhou](https://github.com/Ritosa2333/eagler-touhou) | CC0-1.0 / MIT |
| TH18: Unconnected Marketeers | `libth18.so` (clean-room C++17 / SDL3 / GLES3) | Authored in-tree (`android/app/src/main/cpp/th18`) | GPL-3.0 |
| TH19: Unfinished Dream of All Living Ghost | `libth19.so` (C++17 / SDL3 / GLES3) | [Ritosa2333/eagler-touhou](https://github.com/Ritosa2333/eagler-touhou) | MIT |
| TH20: Fossilized Wonders | `libth20.so` (wasm2c C + C++17 / SDL2 / FreeType / GLES3) | [saekaze/th20-switch](https://github.com/saekaze/th20-switch) / [Ritosa2333/eagler-touhou](https://github.com/Ritosa2333/eagler-touhou) | CC0-1.0 / MIT |

CI builds `TH Android Launcher.apk` (`arm64-v8a`) with all 15 native engines and `libth06_validation.so`, verifying 16 KiB ELF page alignment, JNI and `SDL_main` exports, JVM unit tests, Android lint, native CTest archive validators, Rust format tests, and APK data-exclusion rules. Physical-device gameplay and audio playback have only been checked for TH06 and TH07; physical-device testing for TH08-TH20 remains open.

## Signed releases and in-app updates

- Signed builds output `TH Android Launcher.apk` for `arm64-v8a` Android devices using a persistent signing keystore so newer builds update in place without losing imported game files, saves, replays, fonts, or settings.
- The launcher checks [GitHub Releases](https://github.com/kilkproduct/TH-Android-Launcher/releases) asynchronously for stable SemVer updates, verifies SHA-256 checksums, package ID, monotonic `versionCode`, and signing certificate match before launching Android's package installer.
- See [docs/release.md](docs/release.md) for signing keystore provisioning and tagged release instructions.

## Credits and third-party libraries

Original Touhou Project games (TH06-TH20) and official cover artwork belong to **Team Shanghai Alice (ZUN)**. This project does not ship copyrighted game files.

In addition to the upstream game engine projects listed above, this launcher builds on:

- **[SDL2](https://github.com/libsdl-org/SDL)**, **[SDL2_image](https://github.com/libsdl-org/SDL_image)**, **[SDL2_ttf](https://github.com/libsdl-org/SDL_ttf)**, and **SDL3 / SDL3_image / SDL3_ttf** (zlib)
- **[FreeType](https://github.com/freetype/freetype)** (FreeType License / GPL-2.0-or-later)
- **[miniaudio](https://github.com/mackron/miniaudio)** by David Reid (MIT-0 / Public Domain)
- **[stb](https://github.com/nothings/stb)** (`stb_image`, `stb_vorbis`) by Sean Barrett (MIT / Public Domain)
- **[Berkeley SoftFloat 3e](https://github.com/ucb-bar/berkeley-softfloat-3)** by John R. Hauser (BSD-3-Clause, used in TH10)
- **[libdeflate](https://github.com/ebiggers/libdeflate)** by Eric Biggers (MIT, used in TH20) and **[zlib](https://github.com/madler/zlib)** (zlib, used in TH20)
- **[WABT (`wasm2c`)](https://github.com/WebAssembly/wabt)** and **[LLVM](https://github.com/llvm/llvm-project)** (`libc++abi` / `libunwind`, Apache-2.0 with LLVM Exception, used in TH20)
- **[wgpu](https://github.com/gfx-rs/wgpu)**, **[winit](https://github.com/rust-windowing/winit)**, and **[cpal](https://github.com/RustAudio/cpal)** (MIT / Apache-2.0, Rust runtime crates used in TH08)
- **[M PLUS 1p](https://github.com/coz-m/MPLUS_FONTS)** by The M+ Project Authors (SIL OFL 1.1) — bundled Japanese font so games render Japanese text without requiring Microsoft's proprietary `msgothic.ttc`
- **[Touhou Patch Center (thpatch)](https://www.thpatch.net/)** (CC BY-SA 4.0) — optional on-demand English translation patches downloaded only when the user taps Install English patch; no patch content is bundled in the APK

Full license texts and pinned commit provenance live in [THIRD_PARTY_LICENSES/README.md](THIRD_PARTY_LICENSES/README.md), [licenses/THIRD_PARTY_NOTICES.md](licenses/THIRD_PARTY_NOTICES.md), and [licenses/dependencies.json](licenses/dependencies.json).

## Documentation

- [Architecture audit](docs/architecture-audit.md)
- [Native Android architecture](docs/android-native-architecture.md)
- [Game compatibility matrix](docs/game-compatibility-matrix.md)
- [TH06-TH20 engine catalogue](docs/engine-catalogue.md)
- [Engine selection policy](docs/engine-selection-policy.md) and [integration guide](docs/engine-integration-guide.md)
- [Audio and music findings](docs/audio-and-music.md)
- [Translations](docs/translations.md)
- [Android ARM64 build instructions](docs/build-android.md)
- [Signed release workflow](docs/release.md)
- [Testing and device-acceptance status](docs/testing/th06.md)
- [Third-party licenses index](THIRD_PARTY_LICENSES/README.md), [notices](licenses/THIRD_PARTY_NOTICES.md), and [dependency inventory](licenses/dependencies.json)

## Copyright concerns

If you believe any content in this repository infringes your copyright or violates licensing requirements, please contact:

**Email:** kilkproduct@protonmail.com

See [TAKEDOWN_REQUESTS.md](./TAKEDOWN_REQUESTS.md) for details on submitting a request.
