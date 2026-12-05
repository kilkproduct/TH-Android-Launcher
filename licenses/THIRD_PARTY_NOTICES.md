# Third-party notices and provenance status

This application combines a Kotlin / Jetpack Compose launcher, SAF importers and archive validators, and 15 native `arm64-v8a` game engines covering **Touhou 06 through Touhou 20**. No original Touhou game data, music, saves, replays, or translations are bundled in the APK. The one bundled font is M PLUS 1p (SIL OFL 1.1); Microsoft's proprietary `msgothic.ttc` is not bundled and can only be installed from a copy the player already owns.

Because the shipped APK links GPL-3.0 engines (`GensokyoClub/th06` and `kauri-off/th08-rs`), binary distribution of the combined APK is subject to GPL-3.0 corresponding-source and license-notice obligations.

## Integrated native engines (TH06-TH20)

- **TH06 — Embodiment of Scarlet Devil (GPL-3.0):** [`GensokyoClub/th06`](https://github.com/GensokyoClub/th06) branch `portable`, pinned commit `1c8ad17d8169ad955c56ee4fb52f86b6f0152e08`, submodule `android/app/src/main/cpp/th06-upstream`. Compiled as `libth06main.so` using SDL2 and GLES2.
- **TH07 — Perfect Cherry Blossom (CC0-1.0):** [`some100/th07`](https://github.com/some100/th07) branch `reallyportable`, pinned commit `7f16bd47c81abb3d10865022dcb722cd3e2cfb08`, submodule `android/app/src/main/cpp/th07-upstream`. Compiled as `libmain.so` using SDL3, SDL3_image, SDL3_ttf, FreeType, miniaudio, and GLES3.
- **TH08 — Imperishable Night (GPL-3.0-or-later):** [`kauri-off/th08-rs`](https://github.com/kauri-off/th08-rs) release `v0.2.1`, pinned commit `7eb235211e71de8d48906908195bfd66ca75068d`, submodule `android/app/src/main/rust/th08-upstream`. Compiled as `libth08.so` in isolated `:th08` using pinned `Cargo.lock` crates (`wgpu`, `winit`, `cpal`, `lewton`, `hound`, `rustysynth`).
- **TH09 — Phantasmagoria of Flower View (MIT):** [`Ritosa2333/th09`](https://github.com/Ritosa2333/th09) (`@SteinsGateON`), pinned commit `e1d44cf4a7eb13eecfacfed5120f112b058d8e7c`, submodule `android/app/src/main/cpp/th09-upstream`, with KSS TH08 codec reference (MIT). Compiled as `libth09.so` using SDL3, miniaudio, and GLES3.
- **TH10 — Mountain of Faith (CC0-1.0 / MIT / BSD-3-Clause):** [`saekaze/th10-switch`](https://github.com/saekaze/th10-switch) (`a75770404838c71a59c36e1d6d933107f345a72c`, `1.00a-r7`, CC0-1.0) wrapping [`Ritosa2333/th10`](https://github.com/Ritosa2333/th10) (MIT) and Berkeley SoftFloat 3e (BSD-3-Clause). Compiled as `libth10.so` using SDL2, FreeType, miniaudio, and GLES3.
- **TH11 — Subterranean Animism (CC0-1.0 / MIT):** [`saekaze/th11-switch`](https://github.com/saekaze/th11-switch) (`085668b174145a96849532f87dc3b6d0f2eb4acf`, CC0-1.0) wrapping [`Ritosa2333/th11`](https://github.com/Ritosa2333/th11) (MIT) and miniaudio (MIT-0). Compiled as `libth11.so` using SDL2, FreeType, and GLES3.
- **TH12 — Undefined Fantastic Object (CC0-1.0 / MIT):** [`saekaze/th12-switch`](https://github.com/saekaze/th12-switch) (`c13dd01b66f561485b171219031f57148766d7c0`, CC0-1.0) wrapping Tweet-META / Ritosa2333 C++20 core (MIT) and miniaudio (MIT-0). Compiled as `libth12.so` using SDL2, FreeType, and GLES3.
- **TH13, TH14, TH16, TH19 (MIT):** [`Ritosa2333/eagler-touhou`](https://github.com/Ritosa2333/eagler-touhou) pinned commit `5f6f3381d3a003490c80ef0d7e0f62db8d57cc7a` (fetched via `scripts/fetch-eagler-upstream.sh`; TH13 core by AgentMystia & YomotsuHisami, MIT). Compiled as `libth13.so`, `libth14.so`, `libth16.so`, and `libth19.so` using SDL3, miniaudio, and GLES3.
- **TH15 — Legacy of Lunatic Kingdom (CC0-1.0 / MIT):** [`saekaze/th15-switch`](https://github.com/saekaze/th15-switch) pinned commit `8865550470233157283e255abe674bb25ef4c380` (CC0-1.0 port glue + MIT core + miniaudio). Compiled as `libth15.so` using SDL2, FreeType, and GLES3.
- **TH17 — Wily Beast and Weakest Creature (CC0-1.0 / MIT):** [`saekaze/th17-switch`](https://github.com/saekaze/th17-switch) pinned commit `2b4ade94307ad5787915b1f2cfa50c707f811107` with pinned `Ritosa2333/eagler-touhou` `ports/th17` at `61b48d3882fab77fe660871da0d1d8ff04a8937b`. Compiled as `libth17.so` using SDL2, SDL2_ttf, miniaudio, and GLES3.
- **TH18 — Unconnected Marketeers (in-tree clean-room engine):** Clean-room native C++17 / SDL3 / SDL3_ttf / GLES3 engine authored directly in `android/app/src/main/cpp/th18` (`libth18.so` in `:th18`). Note: `owo-aya/th18` was rejected and is not used.
- **TH20 — Fossilized Wonders (CC0-1.0 / MIT / Apache-2.0):** [`saekaze/th20-switch`](https://github.com/saekaze/th20-switch) pinned commit `6b4c9f545a890215e931d5cf750df80952be5c5c` with pinned `Ritosa2333/eagler-touhou` `ports/th20` (`85941f0d564cf10378d2af6b14d41a000bd27612`), [`ebiggers/libdeflate`](https://github.com/ebiggers/libdeflate) v1.22 (`2335c047e91cac6fd04cb0fd2769380395149f15`, MIT), [`madler/zlib`](https://github.com/madler/zlib) (`51b7f2abdade71cd9bb0e7a373ef2610ec6f9daf`, zlib), [`llvm/llvm-project`](https://github.com/llvm/llvm-project) `libc++abi`/`libunwind` (`c13b7485b87909fcf739f62cfa382b55407433c0`, Apache-2.0 with LLVM Exception), and [`WebAssembly/wabt`](https://github.com/WebAssembly/wabt) `wasm2c` runtime. Compiled as `libth20.so` using SDL2, FreeType, and GLES3.

## Shared native stacks

- **SDL2 stack (TH06, TH10, TH11, TH12, TH15, TH17, TH20):** pinned submodules [`libsdl-org/SDL`](https://github.com/libsdl-org/SDL) (`c98c4fbff6d8f3016a3ce6685bf8f43433c3efcc`, 2.30.9), [`libsdl-org/SDL_image`](https://github.com/libsdl-org/SDL_image) (`abcf63aa71b4e3ac32120fa9870a6500ddcdcc89`, 2.8.2), and [`libsdl-org/SDL_ttf`](https://github.com/libsdl-org/SDL_ttf) (`4a318f8dfaa1bb6f10e0c5e54052e25d3c7f3440`, 2.22.0) with nested [`freetype/freetype`](https://github.com/freetype/freetype) (`12c5e620858bd503731091e9371d06c0a3e7c967`). SDL2's Java glue is repackaged in the build tree as `org.libsdl.app.sdl2` so it coexists with SDL3's `org.libsdl.app`.
- **SDL3 stack (TH07, TH09, TH13, TH14, TH16, TH18, TH19):** pinned vendored submodules inside `th07-upstream` (`SDL` 3.4.12 at `f87239e71e42da91ca317a12eefb82cfbf3393eb`, `SDL_image` 3.4.4 at `bec9134a26c7d0f31b36d6083c25296e04cabff5`, `SDL_ttf` 3.2.2 at `a1ce3670aec736ecbf0936c43f2f0cc53aa61e5b`, and FreeType `9973564cfa63763a3e4ac67c09147899539b1e07`).
- **Audio & utility single-header libraries:** [`mackron/miniaudio`](https://github.com/mackron/miniaudio) (MIT-0 / Public Domain) and [`nothings/stb`](https://github.com/nothings/stb) (`stb_image`, `stb_vorbis`, MIT / Public Domain). Full license texts are preserved in [`THIRD_PARTY_LICENSES/`](../THIRD_PARTY_LICENSES/README.md).

## Bundled in the APK

- **M PLUS 1p** (`MPLUS1p-Regular.ttf`, The M+ Project Authors, [`coz-m/MPLUS_FONTS`](https://github.com/coz-m/MPLUS_FONTS), **SIL Open Font License 1.1**) — shipped unmodified at `android/app/src/main/assets/font/` with its license at `android/app/src/main/assets/licenses/MPLUS1p-OFL-1.1.txt`.
- **Official cover thumbnails (`drawable-nodpi/th06_poster.webp`..`th20_poster.webp`):** Touhou Project (TH06-TH20) official CD cover artwork belongs to **Team Shanghai Alice (ZUN)**. See [`TAKEDOWN_REQUESTS.md`](../TAKEDOWN_REQUESTS.md) for takedown contact instructions.

## Downloaded on user request, not bundled

- **Touhou Patch Center translation patches ([`https://www.thpatch.net`](https://www.thpatch.net)):** fetched over HTTPS from `https://srv.thpatch.net` only when the user taps Install English patch. Content is published under **CC BY-SA 4.0**, stored only in private app storage, and never bundled in the APK. See [`docs/translations.md`](../docs/translations.md).

## Discovery candidates not integrated

- `CNTianQi233/th06-sdl2`: 32-bit only (`armeabi-v7a`); not linked.
- `owo-aya/th18`: excluded due to missing open-source license and 32-bit pointer layout assumptions; replaced by the clean-room in-tree `android/app/src/main/cpp/th18` engine.
