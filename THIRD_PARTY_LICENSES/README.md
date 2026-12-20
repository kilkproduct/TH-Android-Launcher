# Third-Party Licenses & Notices

This directory holds the license texts and provenance records for third-party
code and artwork integrated into
[TH-Android-Launcher](https://github.com/kilkproduct/TH-Android-Launcher).
The combined APK is distributed under **GPL-3.0** (see [`../LICENSE`](../LICENSE)),
because it links GPL-3.0 engines; every other component stays under its own
license, which is what this index records.

[`dependencies.json`](dependencies.json) is the machine-readable inventory
(pinned submodule commits, CI workflow pins, and toolchain versions). No
Touhou game data, music, saves, replays or translations are bundled in the
APK; user-imported game data belongs to Team Shanghai Alice.

## Game engines (TH06–TH20)

| Title | Component / upstream repository | Pinned commit / version | License | Shipped binary | Notice file |
| :--- | :--- | :--- | :--- | :--- | :--- |
| TH06 | [`GensokyoClub/th06`](https://github.com/GensokyoClub/th06) (`portable`) | `1c8ad17d8169ad955c56ee4fb52f86b6f0152e08` | GPL-3.0 | `libth06main.so` | Submodule `LICENSE` |
| TH07 | [`some100/th07`](https://github.com/some100/th07) (`reallyportable`) | `7f16bd47c81abb3d10865022dcb722cd3e2cfb08` | CC0-1.0 | `libmain.so` | Submodule `LICENSE`; APK copy `../android/app/src/main/assets/licenses/TH07-CC0-1.0.txt` |
| TH08 | [`kauri-off/th08-rs`](https://github.com/kauri-off/th08-rs) (`v0.2.1`) | `7eb235211e71de8d48906908195bfd66ca75068d` | GPL-3.0-or-later | `libth08.so` | Submodule `LICENSE` |
| TH09 | [`Ritosa2333/th09`](https://github.com/Ritosa2333/th09) (`SteinsGateON`) & KSS codec reference | `e1d44cf4a7eb13eecfacfed5120f112b058d8e7c` | MIT | `libth09.so` | `th09-upstream-MIT.txt`, `th08-codec-reference-MIT.txt` |
| TH09.5 | [`N0zoM1z0/th095`](https://github.com/N0zoM1z0/th095) & [`N0zoM1z0/th08`](https://github.com/N0zoM1z0/th08) (d3d8 compatibility backend) | `0dac44c22294bc30015d9f330937afe1d2d9806b` / `55e4aad7cb7d5707f40df86df97530ab5b3830a0` | MIT | `libth095.so` | `th095-upstream-MIT.txt`, `th08-upstream-MIT.txt` |
| TH10 | [`saekaze/th10-switch`](https://github.com/saekaze/th10-switch) & [`Ritosa2333/th10`](https://github.com/Ritosa2333/th10) | `a75770404838c71a59c36e1d6d933107f345a72c` (`1.00a-r7`) | CC0-1.0 / MIT | `libth10.so` | `th10-switch-CC0-1.0.txt`, `th10-Ritosa2333-MIT.txt` |
| TH11 | [`saekaze/th11-switch`](https://github.com/saekaze/th11-switch) & [`Ritosa2333/th11`](https://github.com/Ritosa2333/th11) | `085668b174145a96849532f87dc3b6d0f2eb4acf` | CC0-1.0 / MIT | `libth11.so` | `th11-switch-CC0-1.0.txt`, `th11-Ritosa2333-MIT.txt` |
| TH12 | [`saekaze/th12-switch`](https://github.com/saekaze/th12-switch) & Tweet-META / Ritosa2333 core | `c13dd01b66f561485b171219031f57148766d7c0` | CC0-1.0 / MIT | `libth12.so` | `th12-switch-CC0-1.0.txt`, `th12-upstream-MIT.txt` |
| TH13 | [`Ritosa2333/eagler-touhou`](https://github.com/Ritosa2333/eagler-touhou) (`ports/th13`, AgentMystia & YomotsuHisami core) | `5f6f3381d3a003490c80ef0d7e0f62db8d57cc7a` | MIT | `libth13.so` | `th13-AgentMystia-MIT.txt` |
| TH14 | [`Ritosa2333/eagler-touhou`](https://github.com/Ritosa2333/eagler-touhou) (`ports/th14`) | `5f6f3381d3a003490c80ef0d7e0f62db8d57cc7a` | MIT | `libth14.so` | `th14-eagler-touhou-MIT.txt` |
| TH15 | [`saekaze/th15-switch`](https://github.com/saekaze/th15-switch) | `8865550470233157283e255abe674bb25ef4c380` | CC0-1.0 / MIT | `libth15.so` | `th15-saekaze-CC0-MIT.txt` |
| TH16 | [`Ritosa2333/eagler-touhou`](https://github.com/Ritosa2333/eagler-touhou) (`ports/th16`) | `5f6f3381d3a003490c80ef0d7e0f62db8d57cc7a` | MIT | `libth16.so` | `th16-eagler-touhou-MIT.txt` |
| TH17 | [`saekaze/th17-switch`](https://github.com/saekaze/th17-switch) & [`Ritosa2333/eagler-touhou`](https://github.com/Ritosa2333/eagler-touhou) (`ports/th17`, upstream `61b48d3882fab77fe660871da0d1d8ff04a8937b`) | `2b4ade94307ad5787915b1f2cfa50c707f811107` | CC0-1.0 / MIT | `libth17.so` | `th17-saekaze-CC0-MIT.txt` |
| TH18 | Clean-room native C++17 / SDL3 / GLES3 engine (`../android/app/src/main/cpp/th18`) | In-tree | Project license (GPL-3.0 combined work) | `libth18.so` | Authored directly in this repository |
| TH19 | [`Ritosa2333/eagler-touhou`](https://github.com/Ritosa2333/eagler-touhou) (`ports/th19`) | `5f6f3381d3a003490c80ef0d7e0f62db8d57cc7a` | MIT | `libth19.so` | `th19-eagler-touhou-MIT.txt` |
| TH20 | [`saekaze/th20-switch`](https://github.com/saekaze/th20-switch) & [`Ritosa2333/eagler-touhou`](https://github.com/Ritosa2333/eagler-touhou) (`ports/th20`, upstream `85941f0d564cf10378d2af6b14d41a000bd27612`) | `6b4c9f545a890215e931d5cf750df80952be5c5c` | CC0-1.0 / MIT | `libth20.so` | `th20-saekaze-CC0-MIT.txt` |

## Shared native libraries

| Component | Upstream / source | License | Shipped in APK? | Notice file |
| :--- | :--- | :--- | :--- | :--- |
| SDL2, SDL2_image, SDL2_ttf (`2.30.9` / `2.8.2` / `2.22.0`) | [`libsdl-org/SDL`](https://github.com/libsdl-org/SDL), [`SDL_image`](https://github.com/libsdl-org/SDL_image), [`SDL_ttf`](https://github.com/libsdl-org/SDL_ttf) | zlib | Yes (`libSDL2.so`, `libSDL2_image.so`, `libSDL2_ttf.so`) | `SDL-zlib.txt` |
| SDL3, SDL3_image, SDL3_ttf (`3.4.12` / `3.4.4` / `3.2.2`) | [`libsdl-org/SDL`](https://github.com/libsdl-org/SDL) (vendored inside `th07-upstream`) | zlib | Yes (`libSDL3.so`, `libSDL3_image.so`, `libSDL3_ttf.so`) | `SDL-zlib.txt` |
| FreeType | [`freetype/freetype`](https://github.com/freetype/freetype) | FreeType License (FTL) / GPL-2.0+ (FTL used here) | Yes (linked in SDL_ttf & native engines) | `FreeType-FTL.txt` |
| miniaudio (0.11.25) | [`mackron/miniaudio`](https://github.com/mackron/miniaudio) (David Reid) | MIT-0 / Public Domain | Yes (compiled inside TH07, TH09–TH19) | `miniaudio-MIT-or-PD.txt` |
| stb (`stb_image`, `stb_vorbis`) | [`nothings/stb`](https://github.com/nothings/stb) (Sean Barrett) | MIT / Public Domain | Yes (compiled inside SDL_image & native engines) | `stb_image-MIT-or-PD.txt`, `stb_vorbis-MIT-or-PD.txt` |
| Berkeley SoftFloat 3e | [`ucb-bar/berkeley-softfloat-3`](https://github.com/ucb-bar/berkeley-softfloat-3) (John R. Hauser) | BSD-3-Clause | Yes (compiled inside `libth10.so`) | `SoftFloat-3e-BSD-3-Clause.txt` |
| libdeflate v1.22 | [`ebiggers/libdeflate`](https://github.com/ebiggers/libdeflate) (`2335c047e91cac6fd04cb0fd2769380395149f15`) | MIT | Yes (compiled inside `libth20.so`) | `libdeflate-MIT.txt` |
| zlib 1.3.1 | [`madler/zlib`](https://github.com/madler/zlib) (`51b7f2abdade71cd9bb0e7a373ef2610ec6f9daf`) | zlib | Yes (compiled inside `libth20.so`) | `zlib-1.3.1-zlib.txt` |
| WABT (`wasm2c` runtime) | [`WebAssembly/wabt`](https://github.com/WebAssembly/wabt) | Apache-2.0 | Yes (`wasm-rt` compiled inside `libth20.so`) | `WABT-Apache-2.0.txt` |
| LLVM `libc++abi` / `libunwind` | [`llvm/llvm-project`](https://github.com/llvm/llvm-project) (`c13b7485b87909fcf739f62cfa382b55407433c0`) | Apache-2.0 with LLVM Exception | Yes (statically linked into `libth20.so`) | `LLVM-Apache-2.0-WITH-LLVM-exception.txt` |
| TH08 Rust crates (`wgpu`, `winit`, `cpal`, `lewton`, `hound`, `rustysynth`) | [`gfx-rs/wgpu`](https://github.com/gfx-rs/wgpu), [`rust-windowing/winit`](https://github.com/rust-windowing/winit), [`RustAudio/cpal`](https://github.com/RustAudio/cpal) | MIT / Apache-2.0 | Yes (compiled inside `libth08.so` via pinned `Cargo.lock`) | Not vendored; crates ship their own license files upstream |

SDL's zlib license text ([`SDL-zlib.txt`](SDL-zlib.txt)) covers the SDL2 and
SDL3 stacks and their `SDL_image`/`SDL_ttf` companions (same copyright holder
and license). SDL2's Java glue is repackaged in the build tree as
`org.libsdl.app.sdl2` so it coexists with SDL3's `org.libsdl.app`.

## Bundled in the APK

- **M PLUS 1p** (`MPLUS1p-Regular.ttf`, The M+ Project Authors,
  [`coz-m/MPLUS_FONTS`](https://github.com/coz-m/MPLUS_FONTS)): **SIL Open
  Font License 1.1**. Shipped unmodified with its license at
  `../android/app/src/main/assets/licenses/MPLUS1p-OFL-1.1.txt` (the APK ships
  copies of the bundled licenses there).
- **Official cover thumbnails** (`drawable-nodpi/th06_poster.webp` …
  `th20_poster.webp`): Touhou Project (TH06–TH20) cover artwork belongs to
  **Team Shanghai Alice (ZUN)**. See [`../TAKEDOWN_REQUESTS.md`](../TAKEDOWN_REQUESTS.md).
- **TH09.5 tile artwork** (`drawable-nodpi/th095_poster.png`): original
  artwork produced for this repository; it is not Touhou cover art.
- `msgothic.ttc` is deliberately **not** bundled; it can only come from a copy
  the player already owns.

## Downloaded on user request, never bundled

- **Touhou Patch Center** ([`https://www.thpatch.net`](https://www.thpatch.net))
  English translation patches: **CC BY-SA 4.0**. Fetched over HTTPS only when
  the user taps *Install English patch* and stored in private app storage.
  See `../android/app/src/main/java/org/touhou/android/TranslationInstaller.kt` and
  `ThcrapPatch.kt` for the download, validation and storage rules.

## Repository artwork

- **Obtainium badge** (`../docs/badges/get-it-on-obtainium.png`):
  [`ImranR98/Obtainium`](https://github.com/ImranR98/Obtainium), commit
  `c570dccb097e7d5593234c369a359b730a128d5a`, GPL-3.0 (repository license).
- **GitHub badge** (`../docs/badges/get-it-on-github.png`):
  [`Kunzisoft/Github-badge`](https://github.com/Kunzisoft/Github-badge), commit
  `ac55e316561afb28013dc4e4711011a523828514`, CC-BY-SA 3.0.

## Upstream subdirectories explicitly excluded from Android builds

- `th09_web/launcher/` (browser launcher/packaging scripts; not built or bundled).
- `th09_web/sdl-runtime/` and `th09_web/scripts/` (browser JS/WebAssembly loader
  and Node.js `ws` relay server; not built or bundled).
- `th09_web/reference/` and Emscripten SDK metadata (`tools/`):
  development/web-only; not built or bundled.

## Considered and not integrated

- `CNTianQi233/th06-sdl2`: 32-bit (`armeabi-v7a`) only; not linked.
- `owo-aya/th18`: missing an open-source license; replaced by the clean-room
  in-tree TH18 engine (`../android/app/src/main/cpp/th18`).

If anything here is incomplete or incorrect, contact
`kilkproduct@protonmail.com` or follow [`../TAKEDOWN_REQUESTS.md`](../TAKEDOWN_REQUESTS.md).
