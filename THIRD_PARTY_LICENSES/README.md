# Third-Party Licenses & Notices

This directory preserves upstream copyright and license notices for third-party
native libraries and upstream engine components integrated into
`TH-Android-Launcher` (overall project license: **GPL-3.0-only**, compatible with
all permissive/weak-copyleft notices listed below).

See also `licenses/THIRD_PARTY_NOTICES.md` and `licenses/dependencies.json` for
the complete inventory covering TH06, TH07, TH08, TH09, TH10, TH11, and TH12.

## TH12 Native Integration Components

| Component | Upstream / Source | License | GPL-3.0 Compatibility | Shipped in Android APK? | Notice File |
| :--- | :--- | :--- | :--- | :--- | :--- |
| `th12-upstream` Switch/SDL2 port & build glue | `https://github.com/saekaze/th12-switch` (`c13dd01b66f561485b171219031f57148766d7c0`) | CC0-1.0 | Compatible | Yes (`libth12.so`) | `th12-switch-CC0-1.0.txt` |
| `th12-upstream` core C++20 gameplay & engine reconstruction | `Tweet-META` / `Ritosa2333` (`upstream/NOTICE-upstream.md`) | MIT | Compatible | Yes (`libth12.so`) | `th12-upstream-MIT.txt` |
| `miniaudio` (`portable/sdl/third_party/miniaudio.h`) | David Reid | MIT-0 / Public Domain (dual) | Compatible | Yes (compiled inside `libth12.so`) | `miniaudio-MIT-or-PD.txt` |
| `SDL2` | Simple DirectMedia Layer (`libsdl-org/SDL`) | zlib | Compatible | Yes (`libSDL2.so`, shared with TH06/TH10/TH11) | `../licenses/THIRD_PARTY_NOTICES.md` |
| `FreeType` | FreeType Project | FreeType License (FTL) / GPL-2.0+ | Compatible | Yes (statically linked in `libth12.so`) | `FreeType-FTL.txt` |

## TH11 Native Integration Components

| Component | Upstream / Source | License | GPL-3.0 Compatibility | Shipped in Android APK? | Notice File |
| :--- | :--- | :--- | :--- | :--- | :--- |
| `th11-upstream` Switch/SDL2 port & build glue | `https://github.com/saekaze/th11-switch` (`085668b174145a96849532f87dc3b6d0f2eb4acf`) | CC0-1.0 | Compatible | Yes (`libth11.so`) | `th11-switch-CC0-1.0.txt` |
| `th11-upstream` core C++17 game & platform reconstruction | `https://github.com/Ritosa2333/th11` | MIT | Compatible | Yes (`libth11.so`) | `th11-Ritosa2333-MIT.txt` |
| `miniaudio` (`portable/sdl/third_party/miniaudio.h`) | David Reid | MIT-0 / Public Domain (dual) | Compatible | Yes (compiled inside `libth11.so`) | `miniaudio-MIT-or-PD.txt` |
| `SDL2` | Simple DirectMedia Layer (`libsdl-org/SDL`) | zlib | Compatible | Yes (`libSDL2.so`, shared with TH06/TH10) | `../licenses/THIRD_PARTY_NOTICES.md` |
| `FreeType` | FreeType Project | FreeType License (FTL) / GPL-2.0+ | Compatible | Yes (statically linked in `libth11.so`) | `FreeType-FTL.txt` |

## TH10 Native Integration Components

| Component | Upstream / Source | License | GPL-3.0 Compatibility | Shipped in Android APK? | Notice File |
| :--- | :--- | :--- | :--- | :--- | :--- |
| `th10-upstream` Switch/SDL2 port & build glue | `https://github.com/saekaze/th10-switch` (`a75770404838c71a59c36e1d6d933107f345a72c`, `1.00a-r7`) | CC0-1.0 | Compatible | Yes (`libth10.so`) | `th10-switch-CC0-1.0.txt` |
| `th10-upstream` core C++17 game & platform reconstruction | `https://github.com/Ritosa2333/th10` (confirmed in `Ritosa2333/th10#3`) | MIT | Compatible | Yes (`libth10.so`) | `th10-Ritosa2333-MIT.txt` |
| Berkeley SoftFloat Release 3e (`rebuild/third_party/softfloat.c`) | John R. Hauser / Regents of the University of California | BSD-3-Clause | Compatible | Yes (compiled inside `libth10.so`) | `SoftFloat-3e-BSD-3-Clause.txt` |
| `miniaudio` (`portable/sdl/third_party/miniaudio.h`) | David Reid | MIT-0 / Public Domain (dual) | Compatible | Yes (compiled inside `libth10.so`) | `miniaudio-MIT-or-PD.txt` |
| `stb_image` / `stb_vorbis` (`portable/sdl/third_party/`) | Sean Barrett | MIT / Public Domain (dual) | Compatible | Yes (compiled inside `libth10.so`) | `stb_image-MIT-or-PD.txt`, `stb_vorbis-MIT-or-PD.txt` |
| `SDL2` | Simple DirectMedia Layer (`libsdl-org/SDL`) | zlib | Compatible | Yes (`libSDL2.so`, shared with TH06) | `../licenses/THIRD_PARTY_NOTICES.md` |
| `FreeType` | FreeType Project | FreeType License (FTL) / GPL-2.0+ | Compatible | Yes (statically linked in `libth10.so`) | `FreeType-FTL.txt` |

## TH09 Native Integration Components

| Component | Upstream / Source | License | GPL-3.0 Compatibility | Shipped in Android APK? | Notice File |
| :--- | :--- | :--- | :--- | :--- | :--- |
| `th09-upstream` core C++ engine & shared SDL renderer | `https://github.com/Ritosa2333/th09` (`e1d44cf4a7eb13eecfacfed5120f112b058d8e7c`, `@SteinsGateON`) | MIT (declared in root `README.md`) | Compatible | Yes (`libth09.so`) | `th09-upstream-MIT.txt` |
| TH08-derived archive/resource codec reference | KSS (`th09_web/cpp/licenses/th08-reference-MIT.txt`) | MIT | Compatible | Yes (compiled inside `libth09.so`) | `th08-codec-reference-MIT.txt` |
| `miniaudio` (`portable/sdl/third_party/miniaudio.h`) | David Reid | MIT-0 / Public Domain (dual) | Compatible | Yes (compiled inside `libth09.so`) | `miniaudio-MIT-or-PD.txt` |
| `stb_image` (`portable/sdl/third_party/stb_image.h`) | Sean Barrett | MIT / Public Domain (dual) | Compatible | Yes (compiled inside `libth09.so`) | `stb_image-MIT-or-PD.txt` |
| `stb_vorbis` (`portable/sdl/third_party/stb_vorbis.h`) | Sean Barrett | MIT / Public Domain (dual) | Compatible | Yes (compiled inside `libth09.so`) | `stb_vorbis-MIT-or-PD.txt` |
| `SDL3` | Simple DirectMedia Layer (`libsdl-org/SDL`) | zlib | Compatible | Yes (`libSDL3.so`, shared with TH07) | `SDL3-zlib.txt` |
| `SDL3_ttf` | `libsdl-org/SDL_ttf` | zlib | Compatible | Yes (`libSDL3_ttf.so`, shared with TH07) | `SDL3_ttf-zlib.txt` |
| `FreeType` | FreeType Project | FreeType License (FTL) / GPL-2.0+ | Compatible | Yes (linked in `libSDL3_ttf.so`) | `FreeType-FTL.txt` |

## Upstream Subdirectories Explicitly Excluded From Android Builds

- `th09_web/launcher/` (browser launcher/packaging scripts; carries GPL-3.0 `LICENSE` — not built or bundled).
- `th09_web/sdl-runtime/` and `th09_web/scripts/` (browser JS/WebAssembly loader and Node.js `ws` relay server — not built or bundled).
- `th09_web/reference/` and Emscripten SDK metadata (`tools/`) — development/web-only; not built or bundled.
