# Third-party notices and provenance status

The current app integrates a native Kotlin launcher, TH06 data-import/PBG3 validation code, and the pinned TH07 C++/SDL3 engine. No original Touhou game data, textures, audio, saves, replays, or translations are included. The one bundled font is a redistributable open-licensed face (see "Bundled in the APK"); the proprietary font the original games used is not included. Users import their own data through Android's document picker. The repository has no top-level license declaration for its authored launcher/importer/adapter code; do not infer a license for those files from any engine's license.

## Integrated engines

- **TH06 engine (GPL-3.0):** [`GensokyoClub/th06`](https://github.com/GensokyoClub/th06) branch `portable`, pinned commit `1c8ad17d8169ad955c56ee4fb52f86b6f0152e08`, submodule path `android/app/src/main/cpp/th06-upstream`. This is the Scarlet Devil Devil decompilation's own cross-platform port; it decodes ANM/ECL from the user's imported PBG3 archives and renders through its GLES2 backend.
  - **This dependency is GPL-3.0 and the app links it into the shipped APK.** Distributing a binary built from this tree therefore obliges the distributor to provide the complete corresponding source for the whole combined work under GPL-3.0 terms, and to convey the licence text. The launcher code in this repository is not separately licensed; if a binary is published, resolve that before release.
  - The engine is consumed unmodified as a submodule. The only Android-specific additions maintained here are `th06_android_storage.cpp` (path resolution inside the app's private storage), the generated `Embeds.hpp`, and the SDL2 Java-package repackaging described below.
  - TH06 has **not** passed device acceptance: no launch, gameplay, or audio verification on a physical device is recorded.
- **TH07 engine:** [`some100/th07`](https://github.com/some100/th07), pinned commit `7f16bd47c81abb3d10865022dcb722cd3e2cfb08`, submodule path `android/app/src/main/cpp/th07-upstream`. The upstream project and nested vendored dependencies retain their own license notices. CI builds the integrated stack for `arm64-v8a`; this is package/build evidence, not device gameplay or audio acceptance. Review the checked-out upstream license and dependency notices before redistribution.
- **SDL3, SDL3_image, SDL3_ttf and FreeType:** pinned upstream submodules used by TH07. Their license texts/notices are maintained in the corresponding submodule sources; the app build does not vendor a separate copy outside those pinned sources.
- **SDL2, SDL2_image, SDL2_ttf and FreeType (TH06 stack):** pinned submodules at `sdl2` (`c98c4fbff6d8f3016a3ce6685bf8f43433c3efcc`, release 2.30.9), `sdl2_image` (`abcf63aa71b4e3ac32120fa9870a6500ddcdcc89`, 2.8.2) and `sdl2_ttf` (`4a318f8dfaa1bb6f10e0c5e54052e25d3c7f3440`, 2.22.0) with its nested FreeType (`12c5e620858bd503731091e9371d06c0a3e7c967`). SDL2 and its satellites are zlib-licensed; FreeType uses the FTL/GPLv2 dual licence. Their notices ship in the pinned sources.
  - SDL2's Java glue is compiled from a build-tree copy whose package is rewritten to `org.libsdl.app.sdl2`, because SDL3's glue already occupies `org.libsdl.app` for TH07. No source is modified in the submodule itself.
- **Other TH07 runtime components:** miniaudio, `stb_image`, and related upstream source dependencies remain part of the pinned engine source as indicated by its notices. The exact legal attribution and completeness must be confirmed from the pinned submodule before publishing a distributable build.
- **TH08 engine (GPL-3.0-or-later):** [`kauri-off/th08-rs`](https://github.com/kauri-off/th08-rs) release `v0.2.1`, pinned commit `7eb235211e71de8d48906908195bfd66ca75068d`, submodule path `android/app/src/main/rust/th08-upstream`. Clean-room Rust reimplementation of Touhou 8: Imperishable Night compiled as `libth08.so` (`arm64-v8a`) and hosted in isolated `android:process=":th08"`.
  - **This dependency is GPL-3.0-or-later and packaged in the APK** alongside GPL-3.0 `GensokyoClub/th06`. Any binary distribution must comply with GPL-3.0 corresponding-source and license-text obligations.
  - The submodule stays pristine; `scripts/build-th08-android.py` applies four anchor-checked build-tree patches routing private storage to `filesDir/games/th08` and `filesDir/saves/th08` and binding JNI callbacks to `org.touhou.android`.
  - Transitive Rust crates (`wgpu`, `winit`, `cpal`, `lewton`, `hound`, `rustysynth`, etc.) are pinned by `Cargo.lock` (`--locked` builds). Physical-device runtime verification with retail user data remains pending.

## Bundled in the APK

- **M PLUS 1p** (`MPLUS1p-Regular.ttf`, The M+ Project Authors, **SIL Open Font
  License 1.1**) — shipped at `android/app/src/main/assets/font/` with its licence
  at `assets/licenses/MPLUS1p-OFL-1.1.txt`, and given to both engines as the font
  they draw their text with. Chosen for full coverage of the characters the engines
  use (kanji, full kana, Japanese punctuation, Latin) and because it is
  redistributable. OFL requires that the licence travel with the font, that the
  font not be sold on its own, and that any modified version not use the reserved
  name; this is the unmodified upstream file.

  **MS Gothic (`msgothic.ttc`) is not bundled and cannot be.** It is Microsoft's
  proprietary font; the TH06 engine's own source calls it "nonfree". The app ships
  M PLUS 1p instead, and offers to install MS Gothic only from a copy the user
  supplies on their own device — the app never downloads or redistributes it.

## Downloaded at the user's request, not bundled

- **Touhou Patch Center translation patches:** fetched over HTTPS from `https://srv.thpatch.net` only when the user presses **Install English translation**. Patch content is published by Touhou Patch Center under **CC BY-SA 4.0**; the app stores it in private storage and does not redistribute it. No patch code (thcrap DLL) is loaded — only game-data archives are replaced. See [docs/translations.md](../docs/translations.md).
  - The exact licence of each individually downloaded patch must still be confirmed from its own repository metadata before any redistribution; attribution is by repository name (`thpatch/lang_en`, `nmlgc/base_tsa`).

## Discovery candidates, not integrated dependencies

- `CNTianQi233/th06-sdl2` remains a discovery candidate; it is **not** linked. It was not chosen because it builds 32-bit only (`-m32`, `abiFilters armeabi-v7a`) whereas the packaged ABI is `arm64-v8a`.
- **TH18 (`owo-aya/th18`):** not integrated; blocked by missing open-source license and 32-bit pointer layout assumptions (`sizeof(void*) == 4`).

## Additional integrated native engines (TH09–TH17, TH19, TH20)

- **TH09 (`Ritosa2333/th09`, MIT)**, **TH10 (`saekaze/th10-switch` CC0-1.0 / `Ritosa2333/th10` MIT + Berkeley SoftFloat 3e BSD-3-Clause)**, **TH11 (`saekaze/th11-switch` CC0-1.0 / `Ritosa2333/th11` MIT + miniaudio MIT-0)**, and **TH12 (`saekaze/th12-switch` CC0-1.0 / Tweet-META & Ritosa2333 MIT + miniaudio MIT-0)** are integrated as native `arm64-v8a` libraries (`libth09.so`–`libth12.so`).
- **TH13, TH14, TH16, TH19 (`Ritosa2333/eagler-touhou` at `5f6f3381d3a003490c80ef0d7e0f62db8d57cc7a`, MIT)** are integrated via pinned sparse checkout (`scripts/fetch-eagler-upstream.sh`) as `libth13.so`, `libth14.so`, `libth16.so`, and `libth19.so` (SDL3 / GLES3 / miniaudio).
- **TH15 (`saekaze/th15-switch` at `8865550470233157283e255abe674bb25ef4c380`, CC0-1.0 + MIT)** is integrated as `libth15.so` (SDL2 / FreeType / GLES3 / miniaudio).
- **TH17 (`saekaze/th17-switch` at `2b4ade94307ad5787915b1f2cfa50c707f811107`, CC0-1.0 + MIT, with pinned `eagler-touhou` at `61b48d3882fab77fe660871da0d1d8ff04a8937b`)** is integrated as `libth17.so` (SDL2 / SDL2_ttf / GLES3 / miniaudio).
- **TH20 (`saekaze/th20-switch` at `6b4c9f545a890215e931d5cf750df80952be5c5c`, CC0-1.0 + MIT, with pinned `eagler-touhou` at `85941f0d564cf10378d2af6b14d41a000bd27612`, `libdeflate` v1.22 MIT, `stb_image` MIT/PD, and `wasm2c`-compiled C runtime)** is integrated as `libth20.so` (SDL2 / FreeType / GLES3).
- Full upstream notice files are preserved in `THIRD_PARTY_LICENSES/` (indexed in `THIRD_PARTY_LICENSES/README.md`). Physical-device runtime verification with retail data remains pending for TH08–TH20.

## Distribution warning

The CI workflows build artifacts but do not establish complete third-party legal review or device playability. Do not publish a binary until the exact pinned source trees, transitive dependencies, notices, licensing obligations, and corresponding-source delivery have been reviewed. No stable release is evidenced by this file.
