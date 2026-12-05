# Third-Party Licenses & Notices

This directory preserves upstream copyright and license notices for third-party
native libraries and upstream engine components integrated into
[TH-Android-Launcher](https://github.com/kilkproduct/TH-Android-Launcher)
(overall combined APK obligations follow **GPL-3.0**, compatible with every
permissive and weak-copyleft component listed below).

See also [`licenses/THIRD_PARTY_NOTICES.md`](../licenses/THIRD_PARTY_NOTICES.md)
and [`licenses/dependencies.json`](../licenses/dependencies.json) for the
machine-readable inventory covering TH06 through TH20.

## Game Engines (TH06-TH20)

| Title | Component / Upstream Repository | Pinned Commit / Version | License | Shipped Binary | Notice File |
| :--- | :--- | :--- | :--- | :--- | :--- |
| TH06 | [`GensokyoClub/th06`](https://github.com/GensokyoClub/th06) (`portable`) | `1c8ad17d8169ad955c56ee4fb52f86b6f0152e08` | GPL-3.0 | `libth06main.so` | Submodule `LICENSE` / `../licenses/THIRD_PARTY_NOTICES.md` |
| TH07 | [`some100/th07`](https://github.com/some100/th07) (`reallyportable`) | `7f16bd47c81abb3d10865022dcb722cd3e2cfb08` | CC0-1.0 | `libmain.so` | Submodule `LICENSE` / `../licenses/THIRD_PARTY_NOTICES.md` |
| TH08 | [`kauri-off/th08-rs`](https://github.com/kauri-off/th08-rs) (`v0.2.1`) | `7eb235211e71de8d48906908195bfd66ca75068d` | GPL-3.0-or-later | `libth08.so` | Submodule `LICENSE` / `../licenses/THIRD_PARTY_NOTICES.md` |
| TH09 | [`Ritosa2333/th09`](https://github.com/Ritosa2333/th09) (`@SteinsGateON`) & KSS codec reference | `e1d44cf4a7eb13eecfacfed5120f112b058d8e7c` | MIT | `libth09.so` | `th09-upstream-MIT.txt`, `th08-codec-reference-MIT.txt` |
| TH10 | [`saekaze/th10-switch`](https://github.com/saekaze/th10-switch) & [`Ritosa2333/th10`](https://github.com/Ritosa2333/th10) | `a75770404838c71a59c36e1d6d933107f345a72c` (`1.00a-r7`) | CC0-1.0 / MIT | `libth10.so` | `th10-switch-CC0-1.0.txt`, `th10-Ritosa2333-MIT.txt` |
| TH11 | [`saekaze/th11-switch`](https://github.com/saekaze/th11-switch) & [`Ritosa2333/th11`](https://github.com/Ritosa2333/th11) | `085668b174145a96849532f87dc3b6d0f2eb4acf` | CC0-1.0 / MIT | `libth11.so` | `th11-switch-CC0-1.0.txt`, `th11-Ritosa2333-MIT.txt` |
| TH12 | [`saekaze/th12-switch`](https://github.com/saekaze/th12-switch) & Tweet-META / Ritosa2333 core | `c13dd01b66f561485b171219031f57148766d7c0` | CC0-1.0 / MIT | `libth12.so` | `th12-switch-CC0-1.0.txt`, `th12-upstream-MIT.txt` |
| TH13 | [`Ritosa2333/eagler-touhou`](https://github.com/Ritosa2333/eagler-touhou) (`ports/th13`, AgentMystia & YomotsuHisami core) | `5f6f3381d3a003490c80ef0d7e0f62db8d57cc7a` | MIT | `libth13.so` | `th13-AgentMystia-MIT.txt` |
| TH14 | [`Ritosa2333/eagler-touhou`](https://github.com/Ritosa2333/eagler-touhou) (`ports/th14`) | `5f6f3381d3a003490c80ef0d7e0f62db8d57cc7a` | MIT | `libth14.so` | `th14-eagler-touhou-MIT.txt` |
| TH15 | [`saekaze/th15-switch`](https://github.com/saekaze/th15-switch) | `8865550470233157283e255abe674bb25ef4c380` | CC0-1.0 / MIT | `libth15.so` | `th15-saekaze-CC0-MIT.txt` |
| TH16 | [`Ritosa2333/eagler-touhou`](https://github.com/Ritosa2333/eagler-touhou) (`ports/th16`) | `5f6f3381d3a003490c80ef0d7e0f62db8d57cc7a` | MIT | `libth16.so` | `th16-eagler-touhou-MIT.txt` |
| TH17 | [`saekaze/th17-switch`](https://github.com/saekaze/th17-switch) & [`Ritosa2333/eagler-touhou`](https://github.com/Ritosa2333/eagler-touhou) (`ports/th17`) | `2b4ade94307ad5787915b1f2cfa50c707f811107` (upstream `61b48d3882fab77fe660871da0d1d8ff04a8937b`) | CC0-1.0 / MIT | `libth17.so` | `th17-saekaze-CC0-MIT.txt` |
| TH18 | Clean-room native C++17 / SDL3 / GLES3 engine (`android/app/src/main/cpp/th18`) | In-tree | Project license (GPL-3.0 combined work) | `libth18.so` | Authored directly in this repository |
| TH19 | [`Ritosa2333/eagler-touhou`](https://github.com/Ritosa2333/eagler-touhou) (`ports/th19`) | `5f6f3381d3a003490c80ef0d7e0f62db8d57cc7a` | MIT | `libth19.so` | `th19-eagler-touhou-MIT.txt` |
| TH20 | [`saekaze/th20-switch`](https://github.com/saekaze/th20-switch) & [`Ritosa2333/eagler-touhou`](https://github.com/Ritosa2333/eagler-touhou) (`ports/th20`) | `6b4c9f545a890215e931d5cf750df80952be5c5c` (upstream `85941f0d564cf10378d2af6b14d41a000bd27612`) | CC0-1.0 / MIT | `libth20.so` | `th20-saekaze-CC0-MIT.txt` |

## Native Runtime Libraries, Fonts & Translations

| Component | Upstream / Source | License | Shipped in APK? | Notice File |
| :--- | :--- | :--- | :--- | :--- |
| SDL2, SDL2_image, SDL2_ttf | [`libsdl-org/SDL`](https://github.com/libsdl-org/SDL) (`2.30.9`), [`SDL_image`](https://github.com/libsdl-org/SDL_image) (`2.8.2`), [`SDL_ttf`](https://github.com/libsdl-org/SDL_ttf) (`2.22.0`) | zlib | Yes (`libSDL2.so`, `libSDL2_image.so`, `libSDL2_ttf.so`) | `../licenses/THIRD_PARTY_NOTICES.md` |
| SDL3, SDL3_image, SDL3_ttf | [`libsdl-org/SDL`](https://github.com/libsdl-org/SDL) (`3.4.12`), [`SDL_image`](https://github.com/libsdl-org/SDL_image) (`3.4.4`), [`SDL_ttf`](https://github.com/libsdl-org/SDL_ttf) (`3.2.2`) | zlib | Yes (`libSDL3.so`, `libSDL3_image.so`, `libSDL3_ttf.so`) | `SDL3-zlib.txt`, `SDL3_ttf-zlib.txt` |
| FreeType | [`freetype/freetype`](https://github.com/freetype/freetype) | FreeType License (FTL) / GPL-2.0+ | Yes (linked in SDL_ttf & native engines) | `FreeType-FTL.txt` |
| miniaudio | [`mackron/miniaudio`](https://github.com/mackron/miniaudio) (David Reid) | MIT-0 / Public Domain | Yes (compiled inside TH07, TH09-TH19 engines) | `miniaudio-MIT-or-PD.txt` |
| stb (`stb_image`, `stb_vorbis`) | [`nothings/stb`](https://github.com/nothings/stb) (Sean Barrett) | MIT / Public Domain | Yes (compiled inside SDL_image & native engines) | `stb_image-MIT-or-PD.txt`, `stb_vorbis-MIT-or-PD.txt` |
| Berkeley SoftFloat 3e | [`ucb-bar/berkeley-softfloat-3`](https://github.com/ucb-bar/berkeley-softfloat-3) (John R. Hauser) | BSD-3-Clause | Yes (compiled inside `libth10.so`) | `SoftFloat-3e-BSD-3-Clause.txt` |
| libdeflate v1.22 & zlib 1.3.1 | [`ebiggers/libdeflate`](https://github.com/ebiggers/libdeflate), [`madler/zlib`](https://github.com/madler/zlib) | MIT / zlib | Yes (compiled inside `libth20.so`) | `th20-saekaze-CC0-MIT.txt` |
| WABT (`wasm2c`) & LLVM `libc++abi`/`libunwind` | [`WebAssembly/wabt`](https://github.com/WebAssembly/wabt), [`llvm/llvm-project`](https://github.com/llvm/llvm-project) | Apache-2.0 / Apache-2.0-with-LLVM-exception | Yes (`wasm-rt` compiled inside `libth20.so`) | `th20-saekaze-CC0-MIT.txt` |
| TH08 Rust crates (`wgpu`, `winit`, `cpal`, `lewton`, `hound`, `rustysynth`) | [`gfx-rs/wgpu`](https://github.com/gfx-rs/wgpu), [`rust-windowing/winit`](https://github.com/rust-windowing/winit), [`RustAudio/cpal`](https://github.com/RustAudio/cpal) | MIT / Apache-2.0 | Yes (compiled inside `libth08.so` via `Cargo.lock`) | `../licenses/THIRD_PARTY_NOTICES.md` |
| M PLUS 1p (`MPLUS1p-Regular.ttf`) | [`coz-m/MPLUS_FONTS`](https://github.com/coz-m/MPLUS_FONTS) (The M+ Project Authors) | SIL OFL 1.1 | Yes (`assets/font/MPLUS1p-Regular.ttf`) | `../android/app/src/main/assets/licenses/MPLUS1p-OFL-1.1.txt` |
| Touhou Patch Center (`thpatch`) | [`https://www.thpatch.net`](https://www.thpatch.net) | CC BY-SA 4.0 | No (downloaded on user request into private storage) | `../docs/translations.md` |
| Obtainium badge (`docs/badges/get-it-on-obtainium.png`) | [`ImranR98/Obtainium`](https://github.com/ImranR98/Obtainium) (`assets/graphics/badge_obtainium.png`, commit `c570dccb097e7d5593234c369a359b730a128d5a`) | GPL-3.0 | No (repository README artwork only) | Upstream `LICENSE` |
| GitHub badge (`docs/badges/get-it-on-github.png`) | [`Kunzisoft/Github-badge`](https://github.com/Kunzisoft/Github-badge) (`get-it-on-github.png`, commit `ac55e316561afb28013dc4e4711011a523828514`, based on `@flocke` F-Droid badge) | CC-BY-SA 3.0 | No (repository README artwork only) | Upstream `README.md` |

## Upstream Subdirectories Explicitly Excluded From Android Builds

- `th09_web/launcher/` (browser launcher/packaging scripts — not built or bundled).
- `th09_web/sdl-runtime/` and `th09_web/scripts/` (browser JS/WebAssembly loader and Node.js `ws` relay server — not built or bundled).
- `th09_web/reference/` and Emscripten SDK metadata (`tools/`) — development/web-only; not built or bundled.
